package com.agentdid127.resourcepack.backwards.impl;

import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.JsonUtil;
import com.agentdid127.resourcepack.library.utilities.Logger;
import com.agentdid127.resourcepack.library.utilities.ReviewFindings;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Concrete, concrete powder, and glazed terracotta arrived in 1.12. Below 1.12
 * the client has no texture under either name, and a pack that never shipped one
 * leaves the model pointing at a missing file. Stained clay existed in every
 * color, so a model texture with no PNG in the pack is pointed at the matching
 * clay. This is a stand-in, not an image the pack contained; each change is
 * recorded as a review finding and no image is generated.
 */
public class ConcreteTextureFallbackConverter1_12 extends Converter {
    private static final Pattern LEGACY_NAME = Pattern.compile(
            "^(?:minecraft:)?blocks/(?:concrete_powder|concrete|glazed_terracotta)_"
                    + "(white|orange|magenta|light_blue|yellow|lime|pink|gray|silver|cyan|purple|blue|brown|green|red|black)$");

    public ConcreteTextureFallbackConverter1_12(PackConverter packConverter) {
        super(packConverter);
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        return to < Util.getVersionProtocol(gson, "1.12");
    }

    @Override
    public void convert(Pack pack) throws IOException {
        Path assets = pack.getWorkingPath().resolve("assets");
        if (!Files.isDirectory(assets)) {
            return;
        }
        final Gson gson = packConverter.getGson();
        final List<String> changes = new ArrayList<String>();
        Files.walkFileTree(assets, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String rel = assets.relativize(file).toString().replace(File.separatorChar, '/');
                if (!rel.endsWith(".json") || !rel.contains("/models/")) {
                    return FileVisitResult.CONTINUE;
                }
                JsonObject model = JsonUtil.readJson(gson, file);
                if (model == null || !model.has("textures") || !model.get("textures").isJsonObject()) {
                    return FileVisitResult.CONTINUE;
                }
                String namespace = rel.substring(0, rel.indexOf('/'));
                JsonObject textures = model.getAsJsonObject("textures");
                boolean changed = false;
                for (Map.Entry<String, JsonElement> entry : new ArrayList<Map.Entry<String, JsonElement>>(textures.entrySet())) {
                    if (!entry.getValue().isJsonPrimitive()) {
                        continue;
                    }
                    String value = entry.getValue().getAsString();
                    Matcher matcher = LEGACY_NAME.matcher(value);
                    if (!matcher.matches()) {
                        continue;
                    }
                    String textureNamespace = value.indexOf(':') >= 0 ? value.substring(0, value.indexOf(':')) : namespace;
                    if (!"minecraft".equals(textureNamespace) && value.indexOf(':') >= 0) {
                        continue;
                    }
                    String path = value.substring(value.indexOf(':') + 1);
                    if (Files.isRegularFile(assets.resolve(textureNamespace).resolve("textures")
                            .resolve((path + ".png").replace('/', File.separatorChar)))) {
                        continue;
                    }
                    String replacement = "blocks/hardened_clay_stained_" + matcher.group(1);
                    textures.addProperty(entry.getKey(), value.indexOf(':') >= 0 ? "minecraft:" + replacement : replacement);
                    changes.add(path + " -> " + replacement);
                    changed = true;
                }
                if (changed) {
                    JsonUtil.writeJson(gson, file, model);
                    Logger.debug("Retargeted concrete texture to stained clay in " + file.getFileName());
                }
                return FileVisitResult.CONTINUE;
            }
        });
        if (changes.isEmpty()) {
            return;
        }
        JsonObject finding = ReviewFindings.finding(
                "concrete_texture_stand_in_1_12",
                "Concrete, concrete powder, and glazed terracotta do not exist before 1.12 and the pack has no image "
                        + "for them. Model textures were pointed at the same color of stained clay. "
                        + "No image was generated.",
                changes);
        ReviewFindings.append(pack.getWorkingPath(), gson, Collections.singletonList(finding));
    }
}
