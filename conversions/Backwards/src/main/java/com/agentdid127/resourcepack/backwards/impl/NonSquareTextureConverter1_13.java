package com.agentdid127.resourcepack.backwards.impl;

import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.JsonUtil;
import com.agentdid127.resourcepack.library.utilities.Logger;
import com.agentdid127.resourcepack.library.utilities.ReviewFindings;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Before 1.13 a texture stitched into the block atlas must be square unless it has
 * an animation {@code .mcmeta}. Otherwise the client logs
 * "broken aspect ratio and not an animation". 1.13 removed that check.
 *
 * <p>A model-referenced, non-animated, non-square PNG is padded with transparent
 * pixels at the bottom or right until it is square. Model UVs are in 0–16 of the
 * whole image, so UVs of faces that use that texture are scaled to keep pointing at
 * the same pixels. Only model textures are touched; entity and GUI images are not
 * stitched and may be any shape.
 */
public class NonSquareTextureConverter1_13 extends Converter {
    private static final String[] FACES = {"north", "east", "south", "west", "up", "down"};

    public NonSquareTextureConverter1_13(PackConverter packConverter) {
        super(packConverter);
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        return to < Util.getVersionProtocol(gson, "1.13");
    }

    private static final class Padded {
        final double uScale;
        final double vScale;

        Padded(double uScale, double vScale) {
            this.uScale = uScale;
            this.vScale = vScale;
        }
    }

    @Override
    public void convert(Pack pack) throws IOException {
        final Path assets = pack.getWorkingPath().resolve("assets");
        if (!Files.isDirectory(assets)) {
            return;
        }
        final Gson gson = packConverter.getGson();
        final List<Path> models = new ArrayList<Path>();
        Files.walkFileTree(assets, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String rel = assets.relativize(file).toString().replace(File.separatorChar, '/');
                if (rel.endsWith(".json") && rel.contains("/models/")) {
                    models.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });

        // Pass 1: pad every non-square, non-animated PNG that a model names.
        Map<String, Padded> padded = new HashMap<String, Padded>();
        List<String> report = new ArrayList<String>();
        for (Path model : models) {
            JsonObject json = JsonUtil.readJson(gson, model);
            if (json == null || !json.has("textures") || !json.get("textures").isJsonObject()) {
                continue;
            }
            String namespace = namespaceOfModel(assets, model);
            for (Map.Entry<String, JsonElement> entry : json.getAsJsonObject("textures").entrySet()) {
                if (!entry.getValue().isJsonPrimitive()) {
                    continue;
                }
                String id = textureId(entry.getValue().getAsString(), namespace);
                if (id == null || padded.containsKey(id)) {
                    continue;
                }
                Padded result = padIfNeeded(assets, id, report);
                if (result != null) {
                    padded.put(id, result);
                }
            }
        }
        if (padded.isEmpty()) {
            return;
        }

        // Pass 2: rescale UVs on faces that use a padded texture.
        List<String> notRescaled = new ArrayList<String>();
        for (Path model : models) {
            JsonObject json = JsonUtil.readJson(gson, model);
            if (json == null || !json.has("textures") || !json.get("textures").isJsonObject()) {
                continue;
            }
            String namespace = namespaceOfModel(assets, model);
            JsonObject textures = json.getAsJsonObject("textures");
            Map<String, Padded> byKey = new HashMap<String, Padded>();
            for (Map.Entry<String, JsonElement> entry : textures.entrySet()) {
                if (!entry.getValue().isJsonPrimitive()) {
                    continue;
                }
                String id = textureId(entry.getValue().getAsString(), namespace);
                if (id != null && padded.containsKey(id)) {
                    byKey.put(entry.getKey(), padded.get(id));
                }
            }
            if (byKey.isEmpty()) {
                continue;
            }
            if (!json.has("elements") || !json.get("elements").isJsonArray()) {
                // The elements live in a parent model; their faces cannot be matched from here.
                notRescaled.add(assets.relativize(model).toString().replace(File.separatorChar, '/'));
                continue;
            }
            if (rescale(json.getAsJsonArray("elements"), byKey)) {
                JsonUtil.writeJson(gson, model, json);
            }
        }

        List<JsonObject> findings = new ArrayList<JsonObject>();
        findings.add(ReviewFindings.finding(
                "texture_padded_square_1_12",
                "Pre-1.13 clients reject a non-animated texture that is not square "
                        + "(\"broken aspect ratio and not an animation\"). The image was padded with "
                        + "transparent pixels and model UVs were scaled to match.",
                report));
        if (!notRescaled.isEmpty()) {
            findings.add(ReviewFindings.finding(
                    "padded_texture_uv_not_rescaled",
                    "A model uses a padded texture but its elements are in a parent model, so UVs were not rescaled. "
                            + "Check these models.",
                    notRescaled));
        }
        ReviewFindings.append(pack.getWorkingPath(), gson, findings);
    }

    private Padded padIfNeeded(Path assets, String id, List<String> report) throws IOException {
        int colon = id.indexOf(':');
        String namespace = id.substring(0, colon);
        String path = id.substring(colon + 1);
        Path png = assets.resolve(namespace).resolve("textures").resolve((path + ".png").replace('/', File.separatorChar));
        if (!Files.isRegularFile(png)) {
            return null;
        }
        Path meta = png.resolveSibling(png.getFileName().toString() + ".mcmeta");
        if (Files.exists(meta)) {
            return null;
        }
        BufferedImage image = ImageIO.read(png.toFile());
        if (image == null) {
            return null;
        }
        int w = image.getWidth();
        int h = image.getHeight();
        if (w == h) {
            return null;
        }
        int size = Math.max(w, h);
        BufferedImage square = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        square.getGraphics().drawImage(image, 0, 0, null);
        ImageIO.write(square, "png", png.toFile());
        report.add(path + " " + w + "x" + h + " -> " + size + "x" + size);
        Logger.log("Padded " + path + ".png from " + w + "x" + h + " to " + size + "x" + size);
        return new Padded((double) w / size, (double) h / size);
    }

    private static boolean rescale(JsonArray elements, Map<String, Padded> byKey) {
        boolean changed = false;
        for (JsonElement element : elements) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject object = element.getAsJsonObject();
            if (!object.has("faces") || !object.get("faces").isJsonObject()) {
                continue;
            }
            JsonObject faces = object.getAsJsonObject("faces");
            for (String name : FACES) {
                if (!faces.has(name) || !faces.get(name).isJsonObject()) {
                    continue;
                }
                JsonObject face = faces.getAsJsonObject(name);
                if (!face.has("texture") || !face.get("texture").isJsonPrimitive()) {
                    continue;
                }
                String ref = face.get("texture").getAsString();
                if (!ref.startsWith("#")) {
                    continue;
                }
                Padded scale = byKey.get(ref.substring(1));
                if (scale == null) {
                    continue;
                }
                double[] uv = faceUv(object, face, name);
                if (uv == null) {
                    continue;
                }
                JsonArray out = new JsonArray();
                out.add(new com.google.gson.JsonPrimitive(round(uv[0] * scale.uScale)));
                out.add(new com.google.gson.JsonPrimitive(round(uv[1] * scale.vScale)));
                out.add(new com.google.gson.JsonPrimitive(round(uv[2] * scale.uScale)));
                out.add(new com.google.gson.JsonPrimitive(round(uv[3] * scale.vScale)));
                face.add("uv", out);
                changed = true;
            }
        }
        return changed;
    }

    /** Explicit uv, or the one the game derives from the element bounds. */
    private static double[] faceUv(JsonObject element, JsonObject face, String name) {
        if (face.has("uv") && face.get("uv").isJsonArray() && face.getAsJsonArray("uv").size() == 4) {
            JsonArray uv = face.getAsJsonArray("uv");
            return new double[] {
                    uv.get(0).getAsDouble(), uv.get(1).getAsDouble(),
                    uv.get(2).getAsDouble(), uv.get(3).getAsDouble()};
        }
        if (!element.has("from") || !element.has("to")
                || !element.get("from").isJsonArray() || !element.get("to").isJsonArray()) {
            return null;
        }
        JsonArray from = element.getAsJsonArray("from");
        JsonArray to = element.getAsJsonArray("to");
        if (from.size() != 3 || to.size() != 3) {
            return null;
        }
        double x1 = from.get(0).getAsDouble();
        double y1 = from.get(1).getAsDouble();
        double z1 = from.get(2).getAsDouble();
        double x2 = to.get(0).getAsDouble();
        double y2 = to.get(1).getAsDouble();
        double z2 = to.get(2).getAsDouble();
        if ("down".equals(name)) {
            return new double[] {x1, 16 - z2, x2, 16 - z1};
        } else if ("up".equals(name)) {
            return new double[] {x1, z1, x2, z2};
        } else if ("north".equals(name)) {
            return new double[] {16 - x2, 16 - y2, 16 - x1, 16 - y1};
        } else if ("south".equals(name)) {
            return new double[] {x1, 16 - y2, x2, 16 - y1};
        } else if ("west".equals(name)) {
            return new double[] {z1, 16 - y2, z2, 16 - y1};
        }
        return new double[] {16 - z2, 16 - y2, 16 - z1, 16 - y1};
    }

    private static double round(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    private static String namespaceOfModel(Path assets, Path model) {
        String rel = assets.relativize(model).toString().replace(File.separatorChar, '/');
        return rel.substring(0, rel.indexOf('/'));
    }

    /** {@code namespace:path}, or null for a slot reference. */
    private static String textureId(String value, String defaultNamespace) {
        if (value == null || value.length() == 0 || value.startsWith("#")) {
            return null;
        }
        int colon = value.indexOf(':');
        if (colon >= 0) {
            return value;
        }
        return defaultNamespace + ":" + value;
    }
}
