package com.agentdid127.resourcepack.library;

import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.JsonUtil;
import com.agentdid127.resourcepack.library.utilities.Logger;
import com.agentdid127.resourcepack.library.utilities.ReviewFindings;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 1.13 through 1.21.3 clients bake every model at startup and fail the pack log
 * when an override or blockstate points at a model the pack does not ship and
 * vanilla does not ship either. A minecraft id counts as vanilla only when it is
 * in the bundled model list for that target, not because the path looks like one.
 * Drop the others. Repoint a texture only when
 * the same filename exists at one other path, or when a sapling layer still
 * uses the pre-1.13 {@code item/} texture path. Do not invent PNGs or models.
 * {@code textures/pixel/} references are recorded and left in place.
 */
public class LegacyClientReferenceFixer extends Converter {
    private static final String[] SAPLINGS = {
            "oak_sapling", "spruce_sapling", "birch_sapling", "jungle_sapling",
            "acacia_sapling", "dark_oak_sapling", "mangrove_sapling", "cherry_sapling",
            "pale_oak_sapling"
    };

    private final int to;
    private final Set<String> packModels = new HashSet<String>();
    private final Set<String> packTextures = new HashSet<String>();
    private final Map<String, List<String>> texturesByFile = new HashMap<String, List<String>>();
    private Set<String> vanillaModels;
    private final List<String> droppedOverrides = new ArrayList<String>();
    private final List<String> droppedBlockstates = new ArrayList<String>();
    private final List<String> droppedParents = new ArrayList<String>();
    private final List<String> repointed = new ArrayList<String>();
    private final List<String> missingTextures = new ArrayList<String>();

    public LegacyClientReferenceFixer(PackConverter packConverter, int to) {
        super(packConverter);
        this.to = to;
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        return to >= Util.getVersionProtocol(gson, "1.13")
                && to < Util.getVersionProtocol(gson, "1.21.4");
    }

    @Override
    public void convert(Pack pack) throws IOException {
        Gson gson = packConverter.getGson();
        vanillaModels = vanillaModelsFor(gson);
        Path assets = pack.getWorkingPath().resolve("assets");
        indexAssets(assets);

        Path minecraft = assets.resolve("minecraft");
        rewriteTree(gson, minecraft.resolve("models".replace("/", File.separator)), true);
        rewriteTree(gson, minecraft.resolve("blockstates".replace("/", File.separator)), false);
        writeFindings(pack.getWorkingPath(), gson);
    }

    private void rewriteTree(final Gson gson, Path root, final boolean modelFile) throws IOException {
        if (!Files.isDirectory(root)) {
            return;
        }
        final List<Path> files = new ArrayList<Path>();
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.toString().endsWith(".json")) {
                    files.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        for (Path file : files) {
            JsonElement element = JsonUtil.readJson(gson, file);
            if (element == null || !element.isJsonObject()) {
                continue;
            }
            JsonObject object = element.getAsJsonObject();
            boolean changed = modelFile ? cleanModel(object) : cleanBlockstate(object);
            if (!modelFile && blockstateUnusable(object)) {
                Files.deleteIfExists(file);
                Logger.debug("Removed empty blockstate " + file.getFileName());
                continue;
            }
            if (changed) {
                JsonUtil.writeJson(gson, file, object);
                Logger.debug("Rewrote dangling references in " + file.getFileName());
            }
        }
    }

    private boolean cleanModel(JsonObject object) {
        boolean changed = false;
        if (rewriteCommandTemplate(object)) {
            changed = true;
        }
        if (object.has("parent") && object.get("parent").isJsonPrimitive()) {
            String parent = object.get("parent").getAsString();
            if (!modelResolves(parent)) {
                object.remove("parent");
                droppedParents.add(parent);
                changed = true;
            }
        }
        if (object.has("overrides") && object.get("overrides").isJsonArray()) {
            if (stripModelArray(object.getAsJsonArray("overrides"), droppedOverrides)) {
                changed = true;
            }
        }
        if (object.has("textures") && object.get("textures").isJsonObject()) {
            if (repointTextures(object.getAsJsonObject("textures"))) {
                changed = true;
            }
        }
        return changed;
    }

    /**
     * {@code template_command_block} exists from 1.16.2. Older clients need
     * {@code cube_directional} with the template's face slots filled in.
     */
    private boolean rewriteCommandTemplate(JsonObject object) {
        if (!object.has("parent") || !object.get("parent").isJsonPrimitive()) {
            return false;
        }
        if (to >= Util.getVersionProtocol(packConverter.getGson(), "1.16.2")) {
            return false;
        }
        String path = pathOf(object.get("parent").getAsString());
        if (!"block/template_command_block".equals(path)) {
            return false;
        }
        object.addProperty("parent", "block/cube_directional");
        JsonObject textures = object.has("textures") && object.get("textures").isJsonObject()
                ? object.getAsJsonObject("textures") : new JsonObject();
        String front = textureOr(textures, "front", "block/command_block_front");
        String side = textureOr(textures, "side", "block/command_block_side");
        String back = textureOr(textures, "back", "block/command_block_back");
        JsonObject mapped = new JsonObject();
        mapped.addProperty("particle", back);
        mapped.addProperty("down", side);
        mapped.addProperty("up", side);
        mapped.addProperty("north", front);
        mapped.addProperty("east", side);
        mapped.addProperty("south", back);
        mapped.addProperty("west", side);
        object.add("textures", mapped);
        return true;
    }

    private static String textureOr(JsonObject textures, String key, String fallback) {
        if (textures.has(key) && textures.get(key).isJsonPrimitive()) {
            String value = textures.get(key).getAsString();
            if (value.startsWith("#")) {
                String slot = value.substring(1);
                if (textures.has(slot) && textures.get(slot).isJsonPrimitive()) {
                    return textures.get(slot).getAsString();
                }
            } else if (value.length() > 0) {
                return value;
            }
        }
        return fallback;
    }

    private boolean cleanBlockstate(JsonObject root) {
        boolean changed = false;
        if (root.has("variants") && root.get("variants").isJsonObject()) {
            JsonObject variants = root.getAsJsonObject("variants");
            List<String> remove = new ArrayList<String>();
            for (Map.Entry<String, JsonElement> entry : variants.entrySet()) {
                JsonElement value = entry.getValue();
                if (value.isJsonArray()) {
                    if (stripModelArray(value.getAsJsonArray(), droppedBlockstates)) {
                        changed = true;
                    }
                    if (value.getAsJsonArray().size() == 0) {
                        remove.add(entry.getKey());
                    }
                } else if (value.isJsonObject() && !entryResolves(value.getAsJsonObject(), droppedBlockstates)) {
                    remove.add(entry.getKey());
                    changed = true;
                }
            }
            for (String key : remove) {
                variants.remove(key);
            }
        }
        if (root.has("multipart") && root.get("multipart").isJsonArray()) {
            JsonArray parts = root.getAsJsonArray("multipart");
            for (int i = parts.size() - 1; i >= 0; i--) {
                if (!parts.get(i).isJsonObject()) {
                    continue;
                }
                JsonObject part = parts.get(i).getAsJsonObject();
                if (!part.has("apply")) {
                    continue;
                }
                JsonElement apply = part.get("apply");
                if (apply.isJsonArray()) {
                    if (stripModelArray(apply.getAsJsonArray(), droppedBlockstates)) {
                        changed = true;
                    }
                    if (apply.getAsJsonArray().size() == 0) {
                        parts.remove(i);
                        changed = true;
                    }
                } else if (apply.isJsonObject() && !entryResolves(apply.getAsJsonObject(), droppedBlockstates)) {
                    parts.remove(i);
                    changed = true;
                }
            }
        }
        return changed;
    }

    /**
     * A blockstate with no variants and no multipart parts fails to parse, which is
     * worse than omitting the file and leaving the vanilla block.
     */
    private static boolean blockstateUnusable(JsonObject root) {
        boolean variantsEmpty = !root.has("variants")
                || (root.get("variants").isJsonObject() && root.getAsJsonObject("variants").entrySet().isEmpty());
        boolean multipartEmpty = !root.has("multipart")
                || (root.get("multipart").isJsonArray() && root.getAsJsonArray("multipart").size() == 0);
        return (root.has("variants") || root.has("multipart")) && variantsEmpty && multipartEmpty;
    }

    private boolean stripModelArray(JsonArray array, List<String> dropped) {
        boolean changed = false;
        for (int i = array.size() - 1; i >= 0; i--) {
            if (!array.get(i).isJsonObject()) {
                continue;
            }
            if (!entryResolves(array.get(i).getAsJsonObject(), dropped)) {
                array.remove(i);
                changed = true;
            }
        }
        return changed;
    }

    private boolean entryResolves(JsonObject entry, List<String> dropped) {
        if (!entry.has("model") || !entry.get("model").isJsonPrimitive()) {
            return true;
        }
        String model = entry.get("model").getAsString();
        if (modelResolves(model)) {
            return true;
        }
        dropped.add(model);
        return false;
    }

    private boolean modelResolves(String id) {
        if (id == null || id.length() == 0) {
            return false;
        }
        String namespace = namespaceOf(id);
        String path = pathOf(id);
        if (path.startsWith("builtin/")) {
            return true;
        }
        if (packModels.contains(namespace + ":" + path)) {
            return true;
        }
        if (!"minecraft".equals(namespace)) {
            return false;
        }
        return vanillaModels != null && vanillaModels.contains(path);
    }

    private boolean repointTextures(JsonObject textures) {
        boolean changed = false;
        List<String> keys = new ArrayList<String>(textures.keySet());
        int blockRefs = 0;
        for (String key : keys) {
            if (!textures.get(key).isJsonPrimitive()) {
                continue;
            }
            String value = textures.get(key).getAsString();
            if (!value.startsWith("#") && pathOf(value).startsWith("block/")) {
                blockRefs++;
            }
        }
        for (String key : keys) {
            if (!textures.get(key).isJsonPrimitive()) {
                continue;
            }
            String value = textures.get(key).getAsString();
            if (value.startsWith("#") || value.length() == 0) {
                continue;
            }
            String updated = retargetTexture(value, blockRefs > 0);
            if (updated != null && !updated.equals(value)) {
                textures.addProperty(key, updated);
                repointed.add(value + " -> " + updated);
                changed = true;
            }
        }
        return changed;
    }

    /**
     * @return replacement id, or null to leave the reference unchanged
     */
    private String retargetTexture(String id, boolean preferBlock) {
        String namespace = namespaceOf(id);
        String path = pathOf(id);
        if (packTextures.contains(namespace + ":" + path)) {
            return null;
        }
        String sapling = saplingRetarget(path);
        if (sapling != null) {
            return withNamespace(id, sapling);
        }
        // block/stone is vanilla even when the pack also ships textures/pixel/stone.png.
        // Only a non-vanilla path (ring/ring, item/chicken/texture) may take a unique filename.
        if (isVanillaShaped(path)) {
            return null;
        }
        int slash = path.lastIndexOf('/');
        String file = (slash >= 0 ? path.substring(slash + 1) : path) + ".png";
        List<String> hits = texturesByFile.get(file);
        if (hits != null && hits.size() == 1) {
            return withNamespace(id, hits.get(0));
        }
        if (hits != null && hits.size() > 1) {
            String chosen = chooseTexture(hits, preferBlock);
            if (chosen != null) {
                return withNamespace(id, chosen);
            }
        }
        if (path.startsWith("pixel/") || path.indexOf('/') >= 0 && path.indexOf('/') != path.lastIndexOf('/')
                || (slash >= 0 && !"block".equals(path.substring(0, slash)) && !"item".equals(path.substring(0, slash))
                && !"blocks".equals(path.substring(0, slash)) && !"items".equals(path.substring(0, slash)))) {
            if (!missingTextures.contains(path)) {
                missingTextures.add(path);
            }
        }
        return null;
    }

    private static String chooseTexture(List<String> hits, boolean preferBlock) {
        if (!preferBlock) {
            return null;
        }
        String block = null;
        int blockCount = 0;
        for (String hit : hits) {
            if (hit.startsWith("block/") || hit.startsWith("blocks/")) {
                block = hit;
                blockCount++;
            }
        }
        return blockCount == 1 ? block : null;
    }

    /** Single path segment under block/ or item/. Vanilla resolves these; a same-named PNG elsewhere must not replace them. */
    private static boolean isVanillaShaped(String path) {
        int slash = path.indexOf('/');
        if (slash <= 0 || path.indexOf('/', slash + 1) >= 0) {
            return false;
        }
        String folder = path.substring(0, slash);
        return "block".equals(folder) || "item".equals(folder) || "blocks".equals(folder) || "items".equals(folder);
    }

    private static String saplingRetarget(String path) {
        for (String stem : SAPLINGS) {
            if (("item/" + stem).equals(path) || ("items/" + stem).equals(path)) {
                return "block/" + stem;
            }
        }
        return null;
    }

    private static String withNamespace(String original, String path) {
        int colon = original.indexOf(':');
        if (colon >= 0) {
            return original.substring(0, colon + 1) + path;
        }
        return path;
    }

    private void indexAssets(Path assets) throws IOException {
        packModels.clear();
        packTextures.clear();
        texturesByFile.clear();
        if (!Files.isDirectory(assets)) {
            return;
        }
        Files.walkFileTree(assets, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                String rel = assets.relativize(file).toString().replace('\\', '/');
                int models = rel.indexOf("/models/");
                if (models > 0 && rel.endsWith(".json")) {
                    String namespace = rel.substring(0, models);
                    String model = rel.substring(models + "/models/".length(), rel.length() - ".json".length());
                    packModels.add(namespace + ":" + model);
                    return FileVisitResult.CONTINUE;
                }
                int textures = rel.indexOf("/textures/");
                if (textures > 0 && rel.endsWith(".png")) {
                    String namespace = rel.substring(0, textures);
                    String texture = rel.substring(textures + "/textures/".length(), rel.length() - ".png".length());
                    packTextures.add(namespace + ":" + texture);
                    String fileName = file.getFileName().toString();
                    List<String> list = texturesByFile.get(fileName);
                    if (list == null) {
                        list = new ArrayList<String>();
                        texturesByFile.put(fileName, list);
                    }
                    list.add(texture);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private Set<String> vanillaModelsFor(Gson gson) {
        JsonObject root = JsonUtil.readJsonResource(gson, "/vanilla_models_1_13_1_17.json");
        String[] keys = {
                "1.13", "1.15", "1.16.2", "1.17", "1.18", "1.19", "1.19.3", "1.19.4",
                "1.20", "1.20.2", "1.20.5", "1.21", "1.21.2"
        };
        String key = "1.13";
        for (String candidate : keys) {
            if (to >= Util.getVersionProtocol(gson, candidate)) {
                key = candidate;
            }
        }
        Set<String> set = new HashSet<String>();
        if (root != null && root.has(key) && root.get(key).isJsonArray()) {
            for (JsonElement element : root.getAsJsonArray(key)) {
                if (element.isJsonPrimitive()) {
                    set.add(element.getAsString());
                }
            }
        }
        set.add("builtin/generated");
        set.add("builtin/entity");
        return set;
    }

    private void writeFindings(Path root, Gson gson) throws IOException {
        List<JsonObject> findings = new ArrayList<JsonObject>();
        if (!droppedOverrides.isEmpty()) {
            findings.add(ReviewFindings.finding(
                    "missing_override_model",
                    "Dropped item overrides whose model is not in the pack and is not a vanilla model of the target version.",
                    droppedOverrides));
        }
        if (!droppedBlockstates.isEmpty()) {
            findings.add(ReviewFindings.finding(
                    "missing_blockstate_model",
                    "Dropped blockstate variants whose model is not in the pack and is not a vanilla model of the target version.",
                    droppedBlockstates));
        }
        if (!droppedParents.isEmpty()) {
            findings.add(ReviewFindings.finding(
                    "unresolved_parent",
                    "Removed a parent model that does not resolve in the pack or in target vanilla.",
                    droppedParents));
        }
        if (!repointed.isEmpty()) {
            findings.add(ReviewFindings.finding(
                    "texture_repointed",
                    "Repointed a texture id to a file that is already in the pack, or to the vanilla block sapling texture.",
                    repointed));
        }
        if (!missingTextures.isEmpty()) {
            findings.add(ReviewFindings.finding(
                    "missing_pack_texture",
                    "Texture is not in the pack. No image was generated. The client will still log these paths until the pack ships the PNGs.",
                    missingTextures));
        }
        ReviewFindings.append(root, gson, findings);
    }

    private static String namespaceOf(String id) {
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(0, colon) : "minecraft";
    }

    private static String pathOf(String id) {
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }
}
