package com.agentdid127.resourcepack.forwards.impl.other;

import com.agentdid127.resourcepack.forwards.impl.v26_2.other.BedsSignsConverter26_2;
import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.JsonUtil;
import com.agentdid127.resourcepack.library.utilities.Logger;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

public class ModelConverter extends Converter {
    private final int from;
    private final int to;
    protected String light = "none";

    private Pack pack;
    private boolean vanillaDirLookedUp;
    private Path targetVanillaDir;
    private boolean embeddedLoaded;
    private JsonObject embeddedDeletedItemModels;
    private boolean vanillaStemsLoaded;
    /** Item ids the target version still ships, or null when that list is unavailable. */
    private Set<String> vanillaItemStems;
    /** Embedded table knows this stem still has models/item/<stem>.json. */
    private static final String EMBEDDED_KEEP = "\0keep";
    /**
     * Model ids (relative to {@code models/}, no {@code .json}) whose source parent is
     * {@code builtin/entity}. Collected before files are rewritten.
     */
    private final Set<String> builtinEntityModelIds = new HashSet<>();

    public ModelConverter(PackConverter packConverter, String light, int from, int to) {
        super(packConverter);
        this.light = light;
        this.from = from;
        this.to = to;
        pack = null;
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        return true;
    }

    /**
     * Runs findfiles with the directory Models
     *
     * @param pack
     * @throws IOException
     */
    @Override
    public void convert(Pack pack) throws IOException {
        this.pack = pack;
        builtinEntityModelIds.clear();
        Path models = pack.getWorkingPath().resolve("assets/minecraft/models".replace("/", File.separator));
        if (models.toFile().exists()) {
            Logger.addTab();
            collectBuiltinEntityModels(models, models);
            findFiles(models);
            Logger.subTab();
        }
        clampNonMinecraftModelUvs(pack);
    }

    /**
     * 26.1+ rejects face UVs outside 0–16 on every namespace, not only
     * {@code assets/minecraft/models} (Animated Java models live elsewhere).
     */
    private void clampNonMinecraftModelUvs(Pack pack) throws IOException {
        if (to < Util.getVersionProtocol(packConverter.getGson(), "26.1")) {
            return;
        }
        Path assets = pack.getWorkingPath().resolve("assets");
        if (!Files.isDirectory(assets)) {
            return;
        }
        File[] namespaces = assets.toFile().listFiles();
        if (namespaces == null) {
            return;
        }
        for (File ns : namespaces) {
            if (!ns.isDirectory() || "minecraft".equals(ns.getName())) {
                continue;
            }
            Path models = ns.toPath().resolve("models");
            if (!Files.isDirectory(models)) {
                continue;
            }
            clampModelTree(models);
        }
    }

    private void clampModelTree(Path root) throws IOException {
        File[] children = root.toFile().listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                clampModelTree(child.toPath());
                continue;
            }
            if (!child.getName().endsWith(".json")) {
                continue;
            }
            Path model = child.toPath();
            JsonElement parsed = JsonUtil.readJson(packConverter.getGson(), model);
            if (parsed == null || !parsed.isJsonObject()) {
                continue;
            }
            JsonObject json = parsed.getAsJsonObject();
            if (clampElementFaceUvs(json)
                    && !JsonUtil.readJson(packConverter.getGson(), model).equals(json)) {
                Logger.debug("Clamped out-of-range face UVs in " + model.getFileName());
                JsonUtil.writeJson(packConverter.getGson(), model, json);
            }
        }
    }

    /**
     * Recursively finds {@code .json} models under {@code rootPath} and remaps each.
     *
     * <p>Must walk nested folders (e.g. {@code item/presentation/}). A prior one-level
     * {@code remapModelJsons} left adventure Blockbench UVs unclamped and caused 26.x
     * {@code NativeImage} translucency OOB on TSF presentation boards.
     *
     * @param rootPath models root or subdirectory
     * @throws IOException on IO failure
     */
    protected void findFiles(Path rootPath) throws IOException {
        File directory = rootPath.toFile();
        File[] children = directory.listFiles();
        if (children == null) {
            return;
        }
        for (File file : children) {
            Path filePath = file.toPath();
            if (file.isDirectory()) {
                findFiles(filePath);
            } else if (file.getName().endsWith(".json")) {
                remapModelJson(filePath.getParent(), filePath);
            }
        }
    }

    /**
     * Remaps every {@code .json} model directly under {@code rootPath} (non-recursive).
     * Prefer {@link #findFiles(Path)} when nested model folders must be converted.
     *
     * @param rootPath directory of model JSON files
     * @throws IOException on IO failure
     */
    protected void remapModelJsons(Path rootPath) throws IOException {
        if (rootPath.toFile().exists()) {
            try (Stream<Path> pathStream = Files.list(rootPath).filter(path1 -> path1.toString().endsWith(".json"))) {
                pathStream.forEach(modelPath -> {
                    try {
                        this.remapModelJson(rootPath, modelPath);
                    } catch (IOException e) {
                        Util.propagate(e);
                    }
                });
            }
        }
    }

    protected void remapModelJson(Path rootPath, Path model) throws IOException {
        if (!model.toFile().exists()) {
            return;
        }

        try {
            JsonObject jsonObject;
            if (JsonUtil.readJson(packConverter.getGson(), model) != null && JsonUtil.readJson(packConverter.getGson(), model).isJsonObject()) {
                jsonObject = JsonUtil.readJson(packConverter.getGson(), model);
            } else {
                Logger.debug("Could not convert model: " + model.getFileName());
                Logger.addTab();
                if (JsonUtil.readJson(packConverter.getGson(), model) == null) {
                    Logger.debug("Check for Syntax Errors in file.");
                } else {
                    Logger.debug("File is not JSON Object.");
                }
                Logger.subTab();
                return;
            }

            // GUI light system for 1.15.2
            if (!light.equals("none") && (light.equals("front") || light.equals("side"))) {
                Logger.log("Model did not have light, adding light '" + light + "'");
                jsonObject.addProperty("gui_light", light);
            }

            if (jsonObject.has("textures") && jsonObject.get("textures").isJsonObject()) {
                NameConverter nameConverter = packConverter.getConverter(NameConverter.class);

                JsonObject initialTextureObject = jsonObject.getAsJsonObject("textures");
                JsonObject textureObject = initialTextureObject.deepCopy();
                for (Map.Entry<String, JsonElement> entry : initialTextureObject.entrySet()) {
                    String value = entry.getValue().getAsString();
                    textureObject.remove(entry.getKey());

                    // 1.8→1.9: bare layer0 names (e.g. "diamond_sword") need the models
                    // folder prefix ("item/"). Do not rewrite paths that already include a
                    // directory (e.g. "models/armor/noxcrew") — that wrongly produced
                    // missing "item/models/armor/…" refs.
                    if (to >= Util.getVersionProtocol(packConverter.getGson(), "1.9")) {
                        if (entry.getKey().equals("layer0")) {
                            String folder = rootPath.getFileName().toString();
                            boolean bareName = !value.contains("/")
                                && !value.contains(":")
                                && !value.startsWith("#");
                            boolean missingFolderPrefix = !value.startsWith(folder + "/")
                                && !value.startsWith("minecraft:" + folder + "/");
                            if (bareName && missingFolderPrefix) {
                                value = folder + "/" + value;
                            }
                        }
                    }

                    // 1.13 Mappings
                    if (from <= Util.getVersionProtocol(packConverter.getGson(), "1.12.2") &&
                            to >= Util.getVersionProtocol(packConverter.getGson(), "1.13")) {
                        if (value.startsWith("blocks/")) {
                            value = "block/" + sanitizeResourcePath(nameConverter.getBlockMapping_1_13().remap(value.substring("blocks/".length())));
                        } else if (value.startsWith("items/")) {
                            value = "item/" + sanitizeResourcePath(nameConverter.getItemMapping_1_13().remap(value.substring("items/".length())));
                        } else {
                            value = sanitizeResourcePath(value);
                        }
                    }

                    // 1.14 Mappings
                    if (from <= Util.getVersionProtocol(packConverter.getGson(), "1.13.2") &&
                            to >= Util.getVersionProtocol(packConverter.getGson(), "1.14")) {
                        if (value.startsWith("block/")) {
                            value = "block/" + nameConverter.getBlockMapping_1_14().remap(value.substring("block/".length()));
                        }

                        // Dyes
                        if (value.startsWith("item/") && value.contains("dye")) {
                            value = "item/" + nameConverter.getItemMapping_1_14().remap(value.substring("item/".length()));
                        }
                    }

                    // 1.17 Mappings
                    if (from <= Util.getVersionProtocol(packConverter.getGson(), "1.16.5") &&
                            to >= Util.getVersionProtocol(packConverter.getGson(), "1.17")) {
                        if (value.startsWith("block/")) {
                            value = "block/" + sanitizeResourcePath(nameConverter.getBlockMapping_1_17().remap(value.substring("block/".length())));
                        } else if (value.startsWith("item/")) {
                            value = "item/" + sanitizeResourcePath(nameConverter.getItemMapping_1_17().remap(value.substring("item/".length())));
                        }

                        value = sanitizeResourcePath(value);
                    }

                    // 1.19 Mappings
                    if (from <= Util.getVersionProtocol(packConverter.getGson(), "1.18.2") &&
                            to >= Util.getVersionProtocol(packConverter.getGson(), "1.19")) {
                        if (value.startsWith("block/")) {
                            value = "block/" + sanitizeResourcePath(nameConverter.getBlockMapping_1_19().remap(value.substring("block/".length())));
                        }

                        value = sanitizeResourcePath(value);
                    }

                    // 1.19.3 Mappings — prefix bare paths only. Already-namespaced refs
                    // (e.g. tsf:npc/barney/…) must stay intact; "minecraft:" + "tsf:…"
                    // produces illegal minecraft:tsf:… resource locations.
                    if (from <= Util.getVersionProtocol(packConverter.getGson(), "1.19.2") &&
                            to >= Util.getVersionProtocol(packConverter.getGson(), "1.19.3")) {
                        if (!value.startsWith("#") && !value.contains(":")) {
                            value = "minecraft:" + value;
                        }
                    }

                    // 1.20.5 Mappings (scute -> turtle_scute)
                    if (from < Util.getVersionProtocol(packConverter.getGson(), "1.20.5") &&
                            to >= Util.getVersionProtocol(packConverter.getGson(), "1.20.5")) {
                        if (value.startsWith("minecraft:item/")) {
                            value = "minecraft:item/" + nameConverter.getItemMapping_1_20_5()
                                    .remap(value.substring("minecraft:item/".length()));
                        } else if (value.startsWith("item/")) {
                            value = "item/" + nameConverter.getItemMapping_1_20_5()
                                    .remap(value.substring("item/".length()));
                        }
                    }

                    // 1.21.9 Mappings (chain -> iron_chain)
                    if (from < Util.getVersionProtocol(packConverter.getGson(), "1.21.9") &&
                            to >= Util.getVersionProtocol(packConverter.getGson(), "1.21.9")) {
                        if (value.startsWith("minecraft:item/")) {
                            value = "minecraft:item/" + nameConverter.getItemMapping_1_21_9()
                                    .remap(value.substring("minecraft:item/".length()));
                        } else if (value.startsWith("item/")) {
                            value = "item/" + nameConverter.getItemMapping_1_21_9()
                                    .remap(value.substring("item/".length()));
                        } else if (value.startsWith("minecraft:block/")) {
                            value = "minecraft:block/" + nameConverter.getBlockMapping_1_21_9()
                                    .remap(value.substring("minecraft:block/".length()));
                        } else if (value.startsWith("block/")) {
                            value = "block/" + nameConverter.getBlockMapping_1_21_9()
                                    .remap(value.substring("block/".length()));
                        }
                    }

                    if (!textureObject.has(entry.getKey())) {
                        textureObject.addProperty(entry.getKey(), value);
                    }
                }

                resolveBarePackTextures(textureObject, model);

                jsonObject.remove("textures");
                jsonObject.add("textures", textureObject);
            }

            // 1.21.11 item models must use one atlas. Blockbench "#empty" / "undefined:"
            // is filled from the blocks missing sprite and rejects the whole bake once
            // other faces live on the items atlas. Named slots such as #all and #base
            // are filled by child models and must stay.
            if (to >= Util.getVersionProtocol(packConverter.getGson(), "1.21.2")
                    && dropUnresolvedTextureFaces(jsonObject)) {
                Logger.debug("Dropped unresolved texture faces in " + model.getFileName());
            }

            // Fix Display Model For Packs (<= 1.8.9)
            if (jsonObject.has("display") &&
                    from <= Util.getVersionProtocol(packConverter.getGson(), "1.8") &&
                    to >= Util.getVersionProtocol(packConverter.getGson(), "1.9")) {
                JsonObject display = updateDisplay(packConverter.getGson(), jsonObject.remove("display").getAsJsonObject());
                jsonObject.add("display", display);
            }

            if (jsonObject.has("overrides")) {
                for (Map.Entry<String, JsonElement> entry : jsonObject.entrySet()) {
                    if (entry.getKey().equals("overrides")) {
                        JsonArray overrides = jsonObject.get("overrides").getAsJsonArray();
                        JsonArray overridesArray = new JsonArray();
                        for (int i = 0; i < overrides.size(); i++) {
                            JsonObject object = overrides.get(i).getAsJsonObject();
                            for (Map.Entry<String, JsonElement> json : object.entrySet()) {
                                if (json.getKey().equals("model")) {
                                    object.addProperty(json.getKey(), sanitizeResourcePath(json.getValue().getAsString()));
                                } else {
                                    object.add(json.getKey(), json.getValue());
                                }
                            }
                            overridesArray.add(object);
                        }
                        jsonObject.add(entry.getKey(), overridesArray);
                    }
                }
            }

            // Parent Stuff
            if (jsonObject.has("parent")) {
                // Change parent to lowercase
                for (Map.Entry<String, JsonElement> entry : jsonObject.entrySet()) {
                    if (entry.getKey().equals("parent")) {
                        String parent = entry.getValue().getAsString().toLowerCase().replace(" ", "_");

                        // Get block/item parents renamed
                        if (from < Util.getVersionProtocol(packConverter.getGson(), "1.13")
                                && to >= Util.getVersionProtocol(packConverter.getGson(), "1.13")) {
                            if (parent.startsWith("block/")) {
                                parent = setParent("block/", "/forwards/blocks.json", parent, "1_13");
                            } else if (parent.startsWith("item/")) {
                                parent = setParent("item/", "/forwards/items.json", parent, "1_13");
                            }
                        }

                        if (from < Util.getVersionProtocol(packConverter.getGson(), "1.14")
                                && to >= Util.getVersionProtocol(packConverter.getGson(), "1.14")) {
                            if (parent.startsWith("block/")) {
                                parent = setParent("block/", "/forwards/blocks.json", parent, "1_14");
                            } else if (parent.startsWith("item/")) {
                                parent = setParent("item/", "/forwards/items.json", parent, "1_14");
                            }
                        }

                        if (from < Util.getVersionProtocol(packConverter.getGson(), "1.17")
                                && to >= Util.getVersionProtocol(packConverter.getGson(), "1.17")) {
                            if (parent.startsWith("block/")) {
                                parent = setParent("block/", "/forwards/blocks.json", parent, "1_17");
                            } else if (parent.startsWith("item/")) {
                                parent = setParent("item/", "/forwards/items.json", parent, "1_17");
                            }
                        }

                        if (from < Util.getVersionProtocol(packConverter.getGson(), "1.19")
                                && to >= Util.getVersionProtocol(packConverter.getGson(), "1.19")) {
                            if (parent.startsWith("block/")) {
                                parent = setParent("block/", "/forwards/blocks.json", parent, "1_19");
                            }
                        }

                        if (to >= Util.getVersionProtocol(packConverter.getGson(), "1.19.3")
                                && from < Util.getVersionProtocol(packConverter.getGson(), "1.19.3")) {
                            // Preserve custom namespaces (tsf:…); only prefix bare parents.
                            if (!parent.startsWith("#") && !parent.contains(":")) {
                                parent = "minecraft:" + parent;
                            }
                        }

                        if (from < Util.getVersionProtocol(packConverter.getGson(), "1.20.5")
                                && to >= Util.getVersionProtocol(packConverter.getGson(), "1.20.5")) {
                            if (parent.startsWith("item/")) {
                                parent = setParent("item/", "/forwards/items.json", parent, "1_20_5");
                            } else if (parent.startsWith("minecraft:item/")) {
                                String remapped = setParent("item/", "/forwards/items.json",
                                        parent.substring("minecraft:".length()), "1_20_5");
                                parent = "minecraft:" + remapped;
                            }
                        }

                        if (from < Util.getVersionProtocol(packConverter.getGson(), "1.21.9")
                                && to >= Util.getVersionProtocol(packConverter.getGson(), "1.21.9")) {
                            if (parent.startsWith("item/")) {
                                parent = setParent("item/", "/forwards/items.json", parent, "1_21_9");
                            } else if (parent.startsWith("minecraft:item/")) {
                                String remapped = setParent("item/", "/forwards/items.json",
                                        parent.substring("minecraft:".length()), "1_21_9");
                                parent = "minecraft:" + remapped;
                            } else if (parent.startsWith("block/")) {
                                parent = setParent("block/", "/forwards/blocks.json", parent, "1_21_9");
                            } else if (parent.startsWith("minecraft:block/")) {
                                String remapped = setParent("block/", "/forwards/blocks.json",
                                        parent.substring("minecraft:".length()), "1_21_9");
                                parent = "minecraft:" + remapped;
                            }
                        }

                        jsonObject.addProperty(entry.getKey(), parent);
                    }
                }
            }


            // New Override System for 1.21.4+
            if (to >= Util.getVersionProtocol(packConverter.getGson(), "1.21.4")
                    && from < Util.getVersionProtocol(packConverter.getGson(), "1.21.4")) {

                // Check for new overrides
                if (jsonObject.has("overrides")) {
                    JsonArray overridesArray = jsonObject.get("overrides").getAsJsonArray();

                    // Convert damages, and model data
                    if (isDamageModel(overridesArray)) {
                        createDamageModel(jsonObject, model);
                    } else if (isCustomModelData(overridesArray)) {
                        createCustomModelData(jsonObject, model);
                    }

                    // remove old damages / CMD overrides (now in assets/minecraft/items/)
                    jsonObject.remove("overrides");

                    // Adventure hosts sometimes are textures+overrides only (no parent/elements).
                    // After stripping overrides the leftover is an invalid bake target while
                    // items/<host>.json fallback still points at minecraft:item/<host> — purple/black.
                    String hostStem = model.getFileName().toString();
                    if (hostStem.endsWith(".json")) {
                        hostStem = hostStem.substring(0, hostStem.length() - ".json".length());
                    }
                    ensureValidHostModel(jsonObject, hostStem);
                    repairGeneratedHostMissingLayer0(jsonObject, hostStem);
                }
            }

            // 1.21.4+ has no builtin/entity model. Shield (and the other entity items)
            // render through items/*.json special models; the base file is display only.
            // Leave the parent in place until item defs are written so a display-only
            // shield is not replaced with minecraft:block/shield.
            if (to >= Util.getVersionProtocol(packConverter.getGson(), "1.21.4")
                    && isBuiltinEntityParent(jsonObject)) {
                jsonObject.remove("parent");
                Logger.debug("Removed builtin/entity parent from " + model.getFileName());
            }

            // 26.x FaceBakery/NativeImage.computeTransparency rejects UVs that round past the
            // sprite (e.g. Blockbench 16.03125 → pixel 513 on a 512² atlas). Clamp to [0, 16].
            if (to >= Util.getVersionProtocol(packConverter.getGson(), "26.1")
                    && clampElementFaceUvs(jsonObject)) {
                Logger.debug("Clamped out-of-range face UVs in " + model.getFileName());
            }

            if (!JsonUtil.readJson(packConverter.getGson(), model).equals(jsonObject)) {
                Logger.debug("Updating Model: " + model.getFileName());
                JsonUtil.writeJson(packConverter.getGson(), model, jsonObject);
            } else {
                Logger.debug("Skipping Model: " + model.getFileName());
            }
        } catch (IOException e) {
            throw Util.propagate(e);
        }
    }

    /**
     * Clamp face {@code uv} components into Minecraft's 0–16 model UV space.
     *
     * <p>Blockbench often emits values like {@code 16.03125}. With {@code texture_size}
     * 512 that becomes pixel 513; 26.x {@code NativeImage.computeTransparency} throws
     * and the item bakes as missing (purple/black) — TSF presentation board.
     *
     * @return true if any value was changed
     */
    private static boolean clampElementFaceUvs(JsonObject jsonObject) {
        if (jsonObject == null || !jsonObject.has("elements") || !jsonObject.get("elements").isJsonArray()) {
            return false;
        }
        boolean changed = false;
        for (JsonElement el : jsonObject.getAsJsonArray("elements")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject element = el.getAsJsonObject();
            if (!element.has("faces") || !element.get("faces").isJsonObject()) {
                continue;
            }
            JsonObject faces = element.getAsJsonObject("faces");
            for (Map.Entry<String, JsonElement> faceEntry : faces.entrySet()) {
                if (!faceEntry.getValue().isJsonObject()) {
                    continue;
                }
                JsonObject face = faceEntry.getValue().getAsJsonObject();
                if (!face.has("uv") || !face.get("uv").isJsonArray()) {
                    continue;
                }
                JsonArray uv = face.getAsJsonArray("uv");
                JsonArray clamped = new JsonArray();
                boolean faceChanged = false;
                for (int i = 0; i < uv.size(); i++) {
                    if (!uv.get(i).isJsonPrimitive() || !uv.get(i).getAsJsonPrimitive().isNumber()) {
                        clamped.add(uv.get(i));
                        continue;
                    }
                    double v = uv.get(i).getAsDouble();
                    double c = Math.max(0.0, Math.min(16.0, v));
                    if (c != v) {
                        faceChanged = true;
                    }
                    // Prefer ints when the value is integral after clamp (keeps JSON tidy).
                    if (c == (long) c) {
                        clamped.add((long) c);
                    } else {
                        clamped.add(c);
                    }
                }
                if (faceChanged) {
                    face.add("uv", clamped);
                    changed = true;
                }
            }
        }
        return changed;
    }

    /**
     * After CMD/damage overrides are migrated to {@code items/}, ensure the host
     * {@code models/item/<host>.json} is still a bakeable model.
     *
     * <p>TSF {@code white_stained_glass} is textures+overrides only; stripping overrides
     * leaves a stub. Replace with a vanilla block-item parent (client jar resolves it).
     * Do not reuse adventure {@code textures.layer0} — that was the wrong fallback.
     */
    private static void ensureValidHostModel(JsonObject jsonObject, String hostStem) {
        if (jsonObject == null || hostStem == null || hostStem.isEmpty()) {
            return;
        }
        boolean hasParent = jsonObject.has("parent") && jsonObject.get("parent").isJsonPrimitive();
        boolean hasElements = jsonObject.has("elements") && jsonObject.get("elements").isJsonArray()
                && jsonObject.getAsJsonArray("elements").size() > 0;
        if (hasParent || hasElements) {
            return;
        }
        // Clear invalid leftover (credit/textures-only) and install vanilla block-item stub.
        for (String key : new ArrayList<>(jsonObject.keySet())) {
            jsonObject.remove(key);
        }
        jsonObject.addProperty("parent", "minecraft:block/" + hostStem);
        Logger.debug("Restored vanilla block parent for override-stripped host model: " + hostStem);
    }

    /**
     * {@code item/generated} with no texture map cannot bake ({@code #particle → #layer0}).
     *
     * <p>Tower Defense {@code red_stained_glass} is only a parent plus CMD overrides. After
     * overrides move to {@code items/}, the host is still that empty generated model and
     * replaces vanilla's block-item. When the target jar no longer ships
     * {@code models/item/&lt;host&gt;.json} and its item definition points at a block model,
     * use that block model as the parent. When the vanilla item model still exists
     * but every pack texture path is missing, copy that model's texture map
     * (acacia sapling's layer0 is {@code minecraft:block/acacia_sapling}).
     */
    private void repairGeneratedHostMissingLayer0(JsonObject jsonObject, String hostStem) throws IOException {
        if (jsonObject == null || hostStem == null || hostStem.isEmpty()) {
            return;
        }
        if (!isGeneratedParent(jsonObject) || hasElements(jsonObject)) {
            return;
        }
        if (!hasNoTextureMap(jsonObject) && !literalTexturesAllMissing(jsonObject)) {
            return;
        }
        String replacement = vanillaReplacementForDeletedItemModel("minecraft:item/" + hostStem);
        if (replacement != null && replacement.startsWith("minecraft:block/")) {
            jsonObject.addProperty("parent", replacement);
            if (jsonObject.has("textures")) {
                jsonObject.remove("textures");
            }
            retargetItemFallback(hostStem, replacement);
            Logger.debug("Repaired generated host without layer0: " + hostStem + " → " + replacement);
            return;
        }
        JsonObject vanillaTextures = vanillaGeneratedTextures(hostStem);
        if (vanillaTextures == null) {
            return;
        }
        jsonObject.add("textures", vanillaTextures);
        Logger.debug("Restored vanilla textures for generated host " + hostStem);
    }

    /**
     * Texture map from the target version's {@code models/item/&lt;stem&gt;.json}
     * when that file is still a generated item. Null if the tree or model is absent.
     */
    private JsonObject vanillaGeneratedTextures(String hostStem) {
        Path vanilla = targetVanillaDir();
        if (vanilla == null || hostStem == null || hostStem.isEmpty()) {
            return null;
        }
        Path modelFile = vanilla.resolve("assets/minecraft/models/item/" + hostStem + ".json");
        if (!Files.isRegularFile(modelFile)) {
            return null;
        }
        try {
            JsonObject root = JsonUtil.readJson(packConverter.getGson(), modelFile);
            if (root == null || !isGeneratedParent(root) || !root.has("textures")
                    || !root.get("textures").isJsonObject()) {
                return null;
            }
            JsonObject textures = root.getAsJsonObject("textures");
            if (textures.entrySet().isEmpty()) {
                return null;
            }
            return textures.deepCopy();
        } catch (IOException e) {
            Logger.debug("Could not read vanilla item model for " + hostStem + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * True when every literal texture path is absent from the pack.
     * {@code #} references are ignored. A mix of present and missing files is kept.
     */
    private boolean literalTexturesAllMissing(JsonObject jsonObject) {
        if (!jsonObject.has("textures") || !jsonObject.get("textures").isJsonObject()) {
            return false;
        }
        boolean sawPath = false;
        for (Map.Entry<String, JsonElement> entry : jsonObject.getAsJsonObject("textures").entrySet()) {
            if (!entry.getValue().isJsonPrimitive()) {
                continue;
            }
            String raw = entry.getValue().getAsString().trim();
            if (raw.isEmpty() || raw.startsWith("#")) {
                continue;
            }
            sawPath = true;
            if (packHasTexture(raw)) {
                return false;
            }
        }
        return sawPath;
    }

    private boolean packHasTexture(String raw) {
        String namespace = "minecraft";
        String path = raw.replace("\\", "/");
        int colon = path.indexOf(':');
        if (colon >= 0) {
            namespace = path.substring(0, colon);
            path = path.substring(colon + 1);
        }
        if (path.isEmpty() || path.contains("..") || pack == null) {
            return false;
        }
        Path png = pack.getWorkingPath()
                .resolve("assets")
                .resolve(namespace)
                .resolve("textures")
                .resolve(path.replace("/", File.separator) + ".png");
        return Files.isRegularFile(png);
    }

    /**
     * Point the item definition's plain-model fallback at the vanilla block model
     * so the client does not bake the host that cited a missing layer0.
     */
    private void retargetItemFallback(String hostStem, String replacement) throws IOException {
        if (pack == null) {
            return;
        }
        Path itemsPath = pack.getWorkingPath().resolve(
                ("assets/minecraft/items/" + hostStem + ".json").replace("/", File.separator));
        if (!Files.isRegularFile(itemsPath)) {
            return;
        }
        JsonObject root = JsonUtil.readJson(packConverter.getGson(), itemsPath);
        if (root == null || !root.has("model") || !root.get("model").isJsonObject()) {
            return;
        }
        String hostId = "minecraft:item/" + hostStem;
        if (retargetModelNode(root.getAsJsonObject("model"), hostId, "item/" + hostStem, replacement)) {
            JsonUtil.writeJson(packConverter.getGson(), itemsPath, root);
        }
    }

    private static boolean retargetModelNode(JsonObject node, String hostId, String shortId, String replacement) {
        if (node == null) {
            return false;
        }
        boolean changed = false;
        if (node.has("model") && node.get("model").isJsonPrimitive()) {
            String model = node.get("model").getAsString();
            if (hostId.equals(model) || shortId.equals(model)) {
                node.addProperty("model", replacement);
                changed = true;
            }
        }
        if (node.has("fallback") && node.get("fallback").isJsonObject()) {
            changed |= retargetModelNode(node.getAsJsonObject("fallback"), hostId, shortId, replacement);
        }
        if (node.has("entries") && node.get("entries").isJsonArray()) {
            for (JsonElement entry : node.getAsJsonArray("entries")) {
                if (entry.isJsonObject()) {
                    changed |= retargetModelNode(entry.getAsJsonObject(), hostId, shortId, replacement);
                }
            }
        }
        return changed;
    }

    private static boolean isGeneratedParent(JsonObject jsonObject) {
        if (!jsonObject.has("parent") || !jsonObject.get("parent").isJsonPrimitive()) {
            return false;
        }
        String parent = jsonObject.get("parent").getAsString();
        return "item/generated".equals(parent) || "minecraft:item/generated".equals(parent);
    }

    private static boolean hasNoTextureMap(JsonObject jsonObject) {
        if (!jsonObject.has("textures") || !jsonObject.get("textures").isJsonObject()) {
            return true;
        }
        return jsonObject.getAsJsonObject("textures").entrySet().isEmpty();
    }

    private static boolean hasElements(JsonObject jsonObject) {
        return jsonObject.has("elements") && jsonObject.get("elements").isJsonArray()
                && jsonObject.getAsJsonArray("elements").size() > 0;
    }

    /**
     * Creates a Damage-based item definition under assets/minecraft/items for 1.21.4+.
     * Schema matches vanilla item defs (minecraft:range_dispatch + minecraft:damage).
     */
    private void createDamageModel(JsonObject oldModel, Path original) throws IOException {
        writeRangeDispatchItemDef(oldModel, original, "damage", "damage");
    }

    /**
     * Creates a Custom Model Data item definition under assets/minecraft/items for 1.21.4+.
     * Schema matches wiki/vanilla: minecraft:range_dispatch + minecraft:custom_model_data,
     * fallback = minecraft:item/&lt;host&gt;, entry models namespaced.
     */
    private void createCustomModelData(JsonObject oldModel, Path original) throws IOException {
        writeRangeDispatchItemDef(oldModel, original, "custom_model_data", "custom_model_data");
    }

    /**
     * Emit assets/minecraft/items/&lt;host&gt;.json from legacy model overrides.
     *
     * @param predicateKey override predicate key (damage or custom_model_data)
     * @param propertyName un-namespaced numeric property id for range_dispatch
     */
    private void writeRangeDispatchItemDef(JsonObject oldModel, Path original, String predicateKey, String propertyName)
            throws IOException {
        if (pack == null) {
            return;
        }
        if (!oldModel.has("overrides") || !oldModel.get("overrides").isJsonArray()) {
            return;
        }

        String hostStem = original.getFileName().toString();
        if (hostStem.endsWith(".json")) {
            hostStem = hostStem.substring(0, hostStem.length() - ".json".length());
        }

        Path itemsPath = pack.getWorkingPath().resolve("assets/minecraft/items");
        if (!itemsPath.toFile().exists()) {
            itemsPath.toFile().mkdirs();
        }

        // Collect + sort by threshold so range_dispatch "last <= value" semantics match CMD order.
        List<JsonObject> sortedEntries = new ArrayList<>();
        int missingOverrides = 0;
        for (JsonElement override : oldModel.get("overrides").getAsJsonArray()) {
            if (!override.isJsonObject()) {
                continue;
            }
            JsonObject overrideObj = override.getAsJsonObject();
            if (!overrideObj.has("predicate") || !overrideObj.get("predicate").isJsonObject()) {
                continue;
            }
            JsonObject predicate = overrideObj.get("predicate").getAsJsonObject();
            if (!predicate.has(predicateKey) || !overrideObj.has("model")) {
                continue;
            }

            JsonObject entry = new JsonObject();
            if (predicate.get(predicateKey).getAsJsonPrimitive().isNumber()) {
                // Prefer integer thresholds when the predicate was an int (CMD); keep doubles for damage.
                if ("custom_model_data".equals(predicateKey)
                        || predicate.get(predicateKey).getAsDouble() == predicate.get(predicateKey).getAsLong()) {
                    entry.addProperty("threshold", predicate.get(predicateKey).getAsLong());
                } else {
                    entry.addProperty("threshold", predicate.get(predicateKey).getAsDouble());
                }
            } else {
                continue;
            }

            String requested = overrideObj.get("model").getAsString();
            String resolved = resolveOverrideModelId(requested);
            if (isPackMissingOverride(requested, resolved)) {
                resolved = "minecraft:item/" + hostStem;
                missingOverrides++;
            }
            JsonObject modelEntry = itemModelForOverride(hostStem, resolved);
            entry.add("model", modelEntry);
            sortedEntries.add(entry);
        }

        sortedEntries.sort(Comparator.comparingDouble(a -> a.get("threshold").getAsDouble()));

        JsonArray entries = new JsonArray();
        for (JsonObject entry : sortedEntries) {
            entries.add(entry);
        }

        JsonObject model = new JsonObject();
        model.addProperty("type", "minecraft:range_dispatch");
        model.addProperty("property", "minecraft:" + propertyName);
        model.add("fallback", itemModelFallback(oldModel, hostStem));
        model.add("entries", entries);

        JsonObject out = new JsonObject();
        out.add("model", model);

        JsonUtil.writeJson(packConverter.getGson(), itemsPath.resolve(original.getFileName().toString()), out);

        if (missingOverrides > 0) {
            JsonObject finding = new JsonObject();
            finding.addProperty("level", "review");
            finding.addProperty("id", "missing_override_model");
            finding.addProperty("count", missingOverrides);
            finding.addProperty("path", "assets/minecraft/items/" + hostStem + ".json");
            finding.addProperty(
                    "msg",
                    missingOverrides + " damage/CMD override model(s) on " + hostStem
                            + " are not in the pack; using host model minecraft:item/" + hostStem);
            List<JsonObject> findings = new ArrayList<>();
            findings.add(finding);
            BedsSignsConverter26_2.appendReviewFindings(
                    pack.getWorkingPath(), packConverter.getGson(), findings);
            Logger.log("Review: missing_override_model @ " + hostStem + " (" + missingOverrides + ")");
        }
    }

    /**
     * True when an override target is neither a pack file nor a vanilla item model.
     * A changed id from {@link #resolveOverrideModelId} is a 1.21.4+ shim replacement and is kept.
     * The threshold stays so later real models are not captured by the previous entry.
     */
    private boolean isPackMissingOverride(String requested, String resolved) {
        String normalized = normalizeItemModelId(requested);
        if (resolved == null || normalized == null || !resolved.equals(normalized)) {
            return false;
        }
        if (packContainsModel(resolved)) {
            return false;
        }
        return !vanillaShipsItem(resolved);
    }

    /**
     * Whether {@code minecraft:item/&lt;stem&gt;} is an item the target version still defines.
     * Prefers the jar list from {@code harness/embed_deleted_item_models.py} so a server
     * without {@code knowledge/vanilla} still keeps honeycomb and drops {@code iron_hoe5}.
     * When that list is missing, falls back to the extracted vanilla tree. If neither is
     * available, keep the id rather than rewriting every still-shipped vanilla item.
     */
    private boolean vanillaShipsItem(String modelId) {
        if (modelId == null || !modelId.startsWith("minecraft:item/")) {
            return false;
        }
        String stem = modelId.substring("minecraft:item/".length());
        if (stem.isEmpty() || stem.indexOf('/') >= 0 || !stem.matches("[a-z0-9_]+")) {
            return false;
        }
        Set<String> stems = vanillaItemStems();
        if (stems != null) {
            return stems.contains(stem);
        }
        Path vanilla = targetVanillaDir();
        if (vanilla == null) {
            return true;
        }
        return Files.isRegularFile(vanilla.resolve("assets/minecraft/models/item/" + stem + ".json"))
                || Files.isRegularFile(vanilla.resolve("assets/minecraft/items/" + stem + ".json"));
    }

    private Set<String> vanillaItemStems() {
        if (!vanillaStemsLoaded) {
            vanillaStemsLoaded = true;
            vanillaItemStems = loadVanillaItemStems();
        }
        return vanillaItemStems;
    }

    private Set<String> loadVanillaItemStems() {
        JsonObject table = JsonUtil.readJsonResource(packConverter.getGson(), "/forwards/vanilla_item_stems.json");
        if (table == null || table.entrySet().isEmpty()) {
            return null;
        }
        int minProtocol = Util.getVersionProtocol(packConverter.getGson(), "1.21.4");
        String best = null;
        for (Map.Entry<String, JsonElement> entry : table.entrySet()) {
            int protocol = Util.getVersionProtocol(packConverter.getGson(), entry.getKey());
            if (protocol < minProtocol || protocol > to || !entry.getValue().isJsonArray()) {
                continue;
            }
            if (best == null || compareVersions(entry.getKey(), best) > 0) {
                best = entry.getKey();
            }
        }
        if (best == null) {
            return null;
        }
        Set<String> stems = new HashSet<>();
        for (JsonElement element : table.getAsJsonArray(best)) {
            if (element.isJsonPrimitive()) {
                stems.add(element.getAsString());
            }
        }
        return stems;
    }

    /**
     * Fallback item model for a host. A shield whose parent is {@code builtin/entity}
     * stays a using-item special model. Every other host keeps
     * {@code minecraft:model} → {@code minecraft:item/<host>}.
     */
    private JsonObject itemModelFallback(JsonObject oldModel, String hostStem) {
        if (isShieldEntityHost(oldModel, hostStem)) {
            return shieldUsingItemModel();
        }
        JsonObject fallback = new JsonObject();
        fallback.addProperty("type", "minecraft:model");
        // Host stem matches vanilla items/<id>.json → model minecraft:item/<id> (do not use custom layer0).
        fallback.addProperty("model", "minecraft:item/" + hostStem);
        return fallback;
    }

    /**
     * CMD/damage entry. Builtin-entity targets of a shield (the display variant) stay
     * {@code minecraft:special}/{@code minecraft:shield}. Geometry overrides stay plain models.
     */
    private JsonObject itemModelForOverride(String hostStem, String resolved) {
        if ("shield".equals(hostStem) && builtinEntityModelIds.contains(modelIdPath(resolved))) {
            return shieldSpecial(normalizeItemModelId(resolved), shieldTransformNeeded());
        }
        JsonObject modelEntry = new JsonObject();
        modelEntry.addProperty("type", "minecraft:model");
        modelEntry.addProperty("model", resolved);
        return modelEntry;
    }

    private boolean isShieldEntityHost(JsonObject oldModel, String hostStem) {
        return "shield".equals(hostStem) && isBuiltinEntityParent(oldModel);
    }

    /** Vanilla {@code items/shield.json}: blocking is {@code using_item}, not a predicate. */
    private JsonObject shieldUsingItemModel() {
        JsonObject condition = new JsonObject();
        condition.addProperty("type", "minecraft:condition");
        condition.addProperty("property", "minecraft:using_item");
        condition.add("on_false", shieldSpecial("minecraft:item/shield", false));
        condition.add("on_true", shieldSpecial("minecraft:item/shield_blocking", false));
        if (shieldTransformNeeded()) {
            condition.add("transformation", shieldTransformation());
        }
        return condition;
    }

    private JsonObject shieldSpecial(String base, boolean withTransform) {
        JsonObject kind = new JsonObject();
        kind.addProperty("type", "minecraft:shield");
        JsonObject node = new JsonObject();
        node.addProperty("type", "minecraft:special");
        node.addProperty("base", base);
        node.add("model", kind);
        if (withTransform) {
            node.add("transformation", shieldTransformation());
        }
        return node;
    }

    /** 26.1+ flips the shield special model. Nested copies would flip it twice. */
    private boolean shieldTransformNeeded() {
        return to >= Util.getVersionProtocol(packConverter.getGson(), "26.1");
    }

    private static JsonObject shieldTransformation() {
        JsonArray identity = new JsonArray();
        identity.add(0.0);
        identity.add(0.0);
        identity.add(0.0);
        identity.add(1.0);
        JsonArray translation = new JsonArray();
        translation.add(0.0);
        translation.add(0.0);
        translation.add(0.0);
        JsonArray scale = new JsonArray();
        scale.add(1.0);
        scale.add(-1.0);
        scale.add(-1.0);
        JsonObject transformation = new JsonObject();
        transformation.add("left_rotation", identity.deepCopy());
        transformation.add("right_rotation", identity);
        transformation.add("scale", scale);
        transformation.add("translation", translation);
        return transformation;
    }

    private static boolean isBuiltinEntityParent(JsonObject model) {
        if (model == null || !model.has("parent") || !model.get("parent").isJsonPrimitive()) {
            return false;
        }
        String parent = model.get("parent").getAsString().toLowerCase(Locale.ROOT).trim();
        return "builtin/entity".equals(parent) || "minecraft:builtin/entity".equals(parent);
    }

    private static String modelIdPath(String modelId) {
        if (modelId == null) {
            return "";
        }
        String cleaned = modelId.trim().toLowerCase(Locale.ROOT);
        if (cleaned.startsWith("minecraft:")) {
            cleaned = cleaned.substring("minecraft:".length());
        }
        return cleaned;
    }

    private void collectBuiltinEntityModels(Path modelsRoot, Path dir) throws IOException {
        File[] files = dir.toFile().listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.isDirectory()) {
                collectBuiltinEntityModels(modelsRoot, file.toPath());
                continue;
            }
            if (!file.getName().endsWith(".json")) {
                continue;
            }
            JsonElement parsed = JsonUtil.readJson(packConverter.getGson(), file.toPath());
            if (parsed == null || !parsed.isJsonObject() || !isBuiltinEntityParent(parsed.getAsJsonObject())) {
                continue;
            }
            String rel = modelsRoot.relativize(file.toPath()).toString().replace('\\', '/');
            if (rel.endsWith(".json")) {
                rel = rel.substring(0, rel.length() - ".json".length());
            }
            builtinEntityModelIds.add(rel);
        }
    }

    /**
     * Remove faces whose {@code #} texture variable does not resolve to a real sprite,
     * and drop elements that have no faces left. Literal texture paths are left alone.
     *
     * <p>A variable that this file does not define is kept when it is a named slot
     * ({@code #all}, {@code #base}, {@code #texture}): child models supply it.
     * Numeric slots and {@code #empty} / {@code #undefined} / {@code #missing} are
     * Blockbench faces with no texture and are removed.
     *
     * @return true if the model changed
     */
    private static boolean dropUnresolvedTextureFaces(JsonObject model) {
        if (model == null || !model.has("elements") || !model.get("elements").isJsonArray()) {
            return false;
        }
        JsonObject textures = model.has("textures") && model.get("textures").isJsonObject()
                ? model.getAsJsonObject("textures")
                : new JsonObject();
        boolean changed = false;
        List<String> badKeys = new ArrayList<>();
        for (Map.Entry<String, JsonElement> textureEntry : textures.entrySet()) {
            if (!textureEntry.getValue().isJsonPrimitive()) {
                continue;
            }
            String value = textureEntry.getValue().getAsString();
            if (value.isEmpty() || value.startsWith("undefined")) {
                badKeys.add(textureEntry.getKey());
            }
        }
        for (String key : badKeys) {
            textures.remove(key);
            changed = true;
        }
        JsonArray kept = new JsonArray();
        for (JsonElement elementValue : model.getAsJsonArray("elements")) {
            if (!elementValue.isJsonObject()) {
                kept.add(elementValue);
                continue;
            }
            JsonObject element = elementValue.getAsJsonObject();
            if (element.has("faces") && element.get("faces").isJsonObject()) {
                JsonObject faces = element.getAsJsonObject("faces");
                List<String> remove = new ArrayList<>();
                for (Map.Entry<String, JsonElement> faceEntry : faces.entrySet()) {
                    if (!faceEntry.getValue().isJsonObject()) {
                        continue;
                    }
                    JsonObject face = faceEntry.getValue().getAsJsonObject();
                    if (!face.has("texture") || !face.get("texture").isJsonPrimitive()) {
                        continue;
                    }
                    String texture = face.get("texture").getAsString();
                    if (texture.startsWith("#") && !textureVariableResolves(textures, texture)) {
                        remove.add(faceEntry.getKey());
                    }
                }
                for (String key : remove) {
                    faces.remove(key);
                    changed = true;
                }
                if (faces.entrySet().isEmpty()) {
                    changed = true;
                    continue;
                }
            }
            kept.add(element);
        }
        if (changed) {
            model.add("elements", kept);
        }
        return changed;
    }

    private static boolean textureVariableResolves(JsonObject textures, String reference) {
        String current = reference;
        Set<String> seen = new HashSet<>();
        while (current != null && current.startsWith("#")) {
            if (!seen.add(current)) {
                return false;
            }
            String key = current.substring(1);
            if (key.isEmpty()) {
                return false;
            }
            if (textures == null || !textures.has(key) || !textures.get(key).isJsonPrimitive()) {
                // Absent named slots are supplied by a child model. Numeric slots and
                // placeholders are Blockbench faces that were never given a texture.
                return !isUnassignedTextureSlot(key);
            }
            current = textures.get(key).getAsString();
        }
        // Blockbench writes #0 -> "undefined:" when a face was never given a texture.
        // The variable resolves, and 1.21.2+ then bakes that string as a sprite name.
        if (current == null || current.isEmpty() || current.startsWith("undefined")) {
            return false;
        }
        return true;
    }

    /** {@code #0} / {@code #empty} with no definition. Named slots ({@code #all}) are not. */
    private static boolean isUnassignedTextureSlot(String key) {
        String name = key.toLowerCase(Locale.ROOT);
        if ("empty".equals(name) || "undefined".equals(name) || "missing".equals(name) || "none".equals(name)) {
            return true;
        }
        if (name.isEmpty()) {
            return true;
        }
        for (int i = 0; i < name.length(); i++) {
            if (!Character.isDigit(name.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String sanitizeResourcePath(String value) {
        if (value == null || value.startsWith("#")) {
            return value;
        }
        return value.toLowerCase(Locale.ROOT).replace(" ", "_").replaceAll("[()]", "");
    }

    /**
     * Ensure model ids used in item defs are namespaced like vanilla (minecraft:item/…).
     * Leaves non-minecraft namespaces untouched.
     */
    private static String normalizeItemModelId(String modelId) {
        if (modelId == null || modelId.isEmpty()) {
            return modelId;
        }
        String cleaned = sanitizeResourcePath(modelId.trim());
        if (cleaned.contains(":")) {
            return cleaned;
        }
        return "minecraft:" + cleaned;
    }

    /**
     * Keep pack-supplied and still-shipped item models. When 1.21.4+ deleted the
     * {@code models/item/&lt;id&gt;.json} shim, use the model id from that version's
     * {@code items/&lt;id&gt;.json} (plain model, or select/range_dispatch fallback).
     */
    private String resolveOverrideModelId(String modelId) {
        String normalized = normalizeItemModelId(modelId);
        if (normalized == null || packContainsModel(normalized)) {
            return normalized;
        }
        String vanilla = vanillaReplacementForDeletedItemModel(normalized);
        if (vanilla != null && !vanilla.equals(normalized)) {
            Logger.debug("CMD model " + normalized + " → " + vanilla
                    + " (models/item shim removed in 1.21.4+)");
            return vanilla;
        }
        return normalized;
    }

    private boolean packContainsModel(String modelId) {
        if (pack == null || modelId == null || modelId.isEmpty()) {
            return false;
        }
        String namespace = "minecraft";
        String path = modelId;
        int colon = modelId.indexOf(':');
        if (colon >= 0) {
            namespace = modelId.substring(0, colon);
            path = modelId.substring(colon + 1);
        }
        if (namespace.isEmpty() || path.isEmpty() || path.contains("..")) {
            return false;
        }
        Path file = pack.getWorkingPath()
                .resolve("assets")
                .resolve(namespace)
                .resolve("models")
                .resolve((path + ".json").replace("/", File.separator));
        return Files.isRegularFile(file);
    }

    /**
     * Replacement from the jar resource baked by harness/embed_deleted_item_models.py.
     *
     * @return model id, {@link #EMBEDDED_KEEP} when the chosen version still ships the
     * item model, or null when no embedded version applies (fall back to knowledge/vanilla)
     */
    private String embeddedReplacement(String stem) {
        JsonObject table = embeddedTable();
        if (table == null || table.entrySet().isEmpty()) {
            return null;
        }
        int minProtocol = Util.getVersionProtocol(packConverter.getGson(), "1.21.4");
        String best = null;
        for (Map.Entry<String, JsonElement> entry : table.entrySet()) {
            int protocol = Util.getVersionProtocol(packConverter.getGson(), entry.getKey());
            if (protocol < minProtocol || protocol > to || !entry.getValue().isJsonObject()) {
                continue;
            }
            if (best == null || compareVersions(entry.getKey(), best) > 0) {
                best = entry.getKey();
            }
        }
        if (best == null) {
            return null;
        }
        JsonObject map = table.getAsJsonObject(best);
        if (!map.has(stem) || !map.get(stem).isJsonPrimitive()) {
            return EMBEDDED_KEEP;
        }
        String id = map.get(stem).getAsString();
        return id.isEmpty() ? EMBEDDED_KEEP : id;
    }

    private JsonObject embeddedTable() {
        if (!embeddedLoaded) {
            embeddedLoaded = true;
            JsonObject loaded = JsonUtil.readJsonResource(packConverter.getGson(), "/forwards/deleted_item_models.json");
            embeddedDeletedItemModels = loaded == null ? new JsonObject() : loaded;
        }
        return embeddedDeletedItemModels;
    }

    /**
     * Blockbench files sometimes store a bare texture name ({@code tower_display})
     * while the PNG lives at {@code textures/item/tower_display.png}. Prefix the
     * folder the pack actually has. A particle slot that names a missing bare
     * texture is pointed at another texture in the same model.
     */
    private void resolveBarePackTextures(JsonObject textureObject, Path modelFile) {
        if (textureObject == null || textureObject.entrySet().isEmpty()) {
            return;
        }
        Path texturesRoot = namespaceTexturesRoot(modelFile);
        if (texturesRoot == null || !Files.isDirectory(texturesRoot)) {
            return;
        }
        String fallbackRef = null;
        for (String key : new ArrayList<>(textureObject.keySet())) {
            if (!textureObject.get(key).isJsonPrimitive()) {
                continue;
            }
            String value = textureObject.get(key).getAsString();
            if (value.startsWith("#")) {
                if (fallbackRef == null) {
                    fallbackRef = value;
                }
                continue;
            }
            String namespace = null;
            String path = value;
            int colon = value.indexOf(':');
            if (colon >= 0) {
                namespace = value.substring(0, colon);
                path = value.substring(colon + 1);
            }
            if (path.contains("/")) {
                if (fallbackRef == null && packTextureExists(texturesRoot, path)) {
                    fallbackRef = "#" + key;
                }
                continue;
            }
            if (path.isEmpty() || path.contains("..")) {
                continue;
            }
            String located = locateBareTexture(texturesRoot, path);
            if (located == null) {
                continue;
            }
            String rewritten = namespace == null ? located : namespace + ":" + located;
            if (!rewritten.equals(value)) {
                textureObject.addProperty(key, rewritten);
                Logger.debug("Bare texture " + value + " → " + rewritten);
            }
            if (fallbackRef == null) {
                fallbackRef = "#" + key;
            }
        }
        if (fallbackRef == null || "#particle".equals(fallbackRef)
                || !textureObject.has("particle") || !textureObject.get("particle").isJsonPrimitive()) {
            return;
        }
        String particle = textureObject.get("particle").getAsString();
        if (isMissingBareTexture(texturesRoot, particle)) {
            textureObject.addProperty("particle", fallbackRef);
            Logger.debug("Missing particle texture " + particle + " → " + fallbackRef);
        }
    }

    private static Path namespaceTexturesRoot(Path modelFile) {
        if (modelFile == null) {
            return null;
        }
        Path cur = modelFile.getParent();
        while (cur != null) {
            Path name = cur.getFileName();
            if (name != null && "models".equals(name.toString())) {
                Path namespaceDir = cur.getParent();
                return namespaceDir == null ? null : namespaceDir.resolve("textures");
            }
            cur = cur.getParent();
        }
        return null;
    }

    private static boolean packTextureExists(Path texturesRoot, String relativePath) {
        if (relativePath == null || relativePath.isEmpty() || relativePath.contains("..")) {
            return false;
        }
        return Files.isRegularFile(texturesRoot.resolve(relativePath.replace("/", File.separator) + ".png"));
    }

    private static String locateBareTexture(Path texturesRoot, String name) {
        String[] prefixes = {"item/", "block/", "misc/", ""};
        for (String prefix : prefixes) {
            String relative = prefix + name;
            if (packTextureExists(texturesRoot, relative)) {
                return relative;
            }
        }
        return null;
    }

    private static boolean isMissingBareTexture(Path texturesRoot, String value) {
        if (value == null || value.isEmpty() || value.startsWith("#")) {
            return false;
        }
        String path = value;
        int colon = value.indexOf(':');
        if (colon >= 0) {
            path = value.substring(colon + 1);
        }
        if (path.isEmpty() || path.contains("/") || path.contains("..")) {
            return false;
        }
        return locateBareTexture(texturesRoot, path) == null;
    }

    /**
     * @return replacement model id when {@code minecraft:item/&lt;stem&gt;} is not a file
     * in the target vanilla tree, or null to keep the original id
     */
    private String vanillaReplacementForDeletedItemModel(String modelId) {
        if (modelId == null || !modelId.startsWith("minecraft:item/")) {
            return null;
        }
        String stem = modelId.substring("minecraft:item/".length());
        if (stem.isEmpty() || stem.indexOf('/') >= 0 || !stem.matches("[a-z0-9_]+")) {
            return null;
        }
        String embedded = embeddedReplacement(stem);
        if (EMBEDDED_KEEP.equals(embedded)) {
            return null;
        }
        if (embedded != null) {
            return embedded.equals(modelId) ? null : embedded;
        }
        Path vanilla = targetVanillaDir();
        if (vanilla == null) {
            return null;
        }
        Path modelFile = vanilla.resolve("assets/minecraft/models/item/" + stem + ".json");
        if (Files.isRegularFile(modelFile)) {
            return null;
        }
        Path itemDef = vanilla.resolve("assets/minecraft/items/" + stem + ".json");
        if (!Files.isRegularFile(itemDef)) {
            return null;
        }
        try {
            JsonObject root = JsonUtil.readJson(packConverter.getGson(), itemDef);
            String display = displayModelFromItemDef(root);
            if (display == null || display.isEmpty() || display.equals(modelId)) {
                return null;
            }
            return display;
        } catch (IOException e) {
            Logger.debug("Could not read vanilla item def for " + stem + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Plain {@code minecraft:model} id, or the fallback of a select/range_dispatch
     * whose fallback is a plain model (bee nest / beehive inventory icon).
     */
    private static String displayModelFromItemDef(JsonObject itemDef) {
        if (itemDef == null || !itemDef.has("model") || !itemDef.get("model").isJsonObject()) {
            return null;
        }
        JsonObject node = itemDef.getAsJsonObject("model");
        if (!node.has("type") || !node.get("type").isJsonPrimitive()) {
            return null;
        }
        String type = node.get("type").getAsString();
        if ("minecraft:model".equals(type) || "model".equals(type)) {
            return plainModelId(node);
        }
        if ("minecraft:select".equals(type) || "minecraft:range_dispatch".equals(type)
                || "select".equals(type) || "range_dispatch".equals(type)) {
            if (node.has("fallback") && node.get("fallback").isJsonObject()) {
                return plainModelId(node.getAsJsonObject("fallback"));
            }
        }
        return null;
    }

    private static String plainModelId(JsonObject node) {
        if (node == null || !node.has("type") || !node.get("type").isJsonPrimitive()) {
            return null;
        }
        String type = node.get("type").getAsString();
        if (!"minecraft:model".equals(type) && !"model".equals(type)) {
            return null;
        }
        if (!node.has("model") || !node.get("model").isJsonPrimitive()) {
            return null;
        }
        String id = node.get("model").getAsString();
        return id.isEmpty() ? null : id;
    }

    /**
     * Newest extracted vanilla tree at or before {@code to} that already uses
     * {@code assets/minecraft/items} (protocol &gt;= 1.21.4).
     */
    private Path targetVanillaDir() {
        if (!vanillaDirLookedUp) {
            vanillaDirLookedUp = true;
            targetVanillaDir = locateTargetVanillaDir();
        }
        return targetVanillaDir;
    }

    private Path locateTargetVanillaDir() {
        int minProtocol = Util.getVersionProtocol(packConverter.getGson(), "1.21.4");
        Path best = null;
        String bestName = null;
        for (Path root : vanillaRoots()) {
            if (root == null || !Files.isDirectory(root)) {
                continue;
            }
            File[] children = root.toFile().listFiles();
            if (children == null) {
                continue;
            }
            for (File child : children) {
                if (!child.isDirectory()) {
                    continue;
                }
                String name = child.getName();
                int protocol = Util.getVersionProtocol(packConverter.getGson(), name);
                if (protocol < minProtocol || protocol > to) {
                    continue;
                }
                if (bestName == null || compareVersions(name, bestName) > 0) {
                    bestName = name;
                    best = child.toPath();
                }
            }
        }
        return best;
    }

    private List<Path> vanillaRoots() {
        List<Path> roots = new ArrayList<>();
        String env = System.getenv("RPC_VANILLA");
        if (env != null && !env.isBlank()) {
            roots.add(Path.of(env));
        }
        String prop = System.getProperty("rpc.vanilla");
        if (prop != null && !prop.isBlank()) {
            roots.add(Path.of(prop));
        }
        roots.add(Path.of("").toAbsolutePath().normalize().resolve("knowledge").resolve("vanilla"));
        if (pack != null && pack.getWorkingPath() != null) {
            Path abs = pack.getWorkingPath().toAbsolutePath().normalize();
            for (Path parent = abs; parent != null; parent = parent.getParent()) {
                roots.add(parent.resolve("knowledge").resolve("vanilla"));
            }
        }
        return roots;
    }

    private static int compareVersions(String left, String right) {
        int[] a = parseVersionParts(left);
        int[] b = parseVersionParts(right);
        if (a == null || b == null) {
            return left.compareTo(right);
        }
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int va = i < a.length ? a[i] : 0;
            int vb = i < b.length ? b[i] : 0;
            if (va != vb) {
                return Integer.compare(va, vb);
            }
        }
        return 0;
    }

    private static int[] parseVersionParts(String name) {
        String[] parts = name.split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return out;
    }

    /**
     * Checks if overrides is damage-based
     *
     * @param overrides old overrides model
     * @return {@code true} if it is a damage-based model
     */
    private boolean isDamageModel(JsonArray overrides) {
        for (JsonElement override : overrides) {
            if (override instanceof JsonObject && override.getAsJsonObject().has("predicate")) {
                JsonObject predicate = override.getAsJsonObject().get("predicate").getAsJsonObject();
                if (predicate.has("damage") && !predicate.has("custom_model_data")) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Checks if overrides is CustomModelData-based
     *
     * @param overrides old overrides model
     * @return {@code true} if it is a CustomModelData-based model
     */
    private boolean isCustomModelData(JsonArray overrides) {
        for (JsonElement override : overrides) {
            if (override instanceof JsonObject && override.getAsJsonObject().has("predicate")) {
                JsonObject predicate = override.getAsJsonObject().get("predicate").getAsJsonObject();
                if (!predicate.has("damage") && predicate.has("custom_model_data")) {
                    return true;
                }
            }
        }
        return false;
    }
    /**
     * Gets parent object and sets a new one
     *
     * @param prefix prefix of file path
     * @param path   File path of json control
     * @param parent Parent String
     * @return New string with changed parent.
     */
    protected String setParent(String prefix, String path, String parent, String item) {
        String parentWithoutPrefix = parent.replace(prefix, "");
        JsonObject file = JsonUtil.readJsonResource(packConverter.getGson(), path).getAsJsonObject(item);
        if (file == null) {
            Logger.debug("Prefix Failed on: " + parent);
            return parent;
        } else {
            return file.has(parentWithoutPrefix) ? prefix + file.get(parentWithoutPrefix).getAsString() : parent;
        }
    }

    protected static JsonObject updateDisplay(Gson gson, JsonObject display) {
        JsonObject defaults = JsonUtil.readJsonResource(gson, "/forwards/display.json");
        if (display == null) {
            return defaults.deepCopy();
        }

        // First Person
        if (display.has("firstperson")) {
            JsonObject firstPerson = display.remove("firstperson").getAsJsonObject();
            display.add("firstperson_righthand", updateDisplayFirstPerson(gson, firstPerson));
        } else if (!display.has("firstperson_righthand")) {
            JsonObject rightHand = defaults.get("firstperson_righthand").getAsJsonObject().deepCopy();
            display.add("firstperson_righthand", rightHand);
        }

        if (!display.has("firstperson_lefthand")) {
            display.add("firstperson_lefthand", getLeftHand(display.get("firstperson_righthand").getAsJsonObject().deepCopy()));
        }

        // Third Person
        if (display.has("thirdperson")) {
            JsonObject thirdPerson = display.remove("thirdperson").getAsJsonObject();
            display.add("thirdperson_righthand", updateDisplayThirdPerson(gson, thirdPerson));
        } else if (!display.has("thirdperson_righthand")) {
            JsonObject rightHand = defaults.get("thirdperson_righthand").getAsJsonObject().deepCopy();
            display.add("thirdperson_righthand", rightHand);
        }

        if (!display.has("thirdperson_lefthand")) {
            display.add("thirdperson_lefthand", getLeftHand(display.get("thirdperson_righthand").getAsJsonObject().deepCopy()));
        }

        if (!display.has("ground")) {
            display.add("ground", defaults.get("ground").getAsJsonObject().deepCopy());
        }

        if (!display.has("head")) {
            display.add("head", defaults.get("head").getAsJsonObject().deepCopy());
        }

        return display;
    }

    private static JsonObject getLeftHand(JsonObject old) {
        JsonObject newObject = old.deepCopy();
        if (old.has("rotation")) {
            JsonArray oldRotation = newObject.remove("rotation").getAsJsonArray();
            JsonArray rotation = new JsonArray();
            rotation.add(oldRotation.get(0).getAsNumber());
            rotation.add(0 - oldRotation.get(1).getAsDouble());
            rotation.add(0 - oldRotation.get(2).getAsDouble());
            newObject.add("rotation", rotation);
        }

        return newObject;
    }

    private static JsonObject updateDisplayFirstPerson(Gson gson, JsonObject old) {
        JsonObject newObject = old.deepCopy();
        if (old.has("rotation")) {
            JsonArray rotation = newObject.remove("rotation").getAsJsonArray();
            newObject.add("rotation", JsonUtil.add(rotation, JsonUtil.asArray(gson, "[0, 45, 0]")));
        }

        if (old.has("translation")) {
            JsonArray translation = newObject.remove("translation").getAsJsonArray();
            newObject.add("translation",
                    JsonUtil.add(
                            JsonUtil.multiply(
                                    JsonUtil.subtract(
                                            translation,
                                            JsonUtil.asArray(gson, "[0, 4, 2]")),
                                    JsonUtil.asArray(gson, "[0.4, 0.4, 0.4]")),
                            JsonUtil.asArray(gson, "[1.13, 3.2, 1.13]")));
        }

        if (old.has("scale")) {
            JsonArray scale = newObject.remove("scale").getAsJsonArray();
            newObject.add("scale", JsonUtil.multiply(scale, JsonUtil.asArray(gson, "[0.4, 0.4, 0.4]")));
        }

        return newObject;
    }

    private static JsonObject updateDisplayThirdPerson(Gson gson, JsonObject old) {
        JsonObject newObject = old.deepCopy();
        if (old.has("rotation")) {
            JsonArray rotation = newObject.remove("rotation").getAsJsonArray();
            newObject.add("rotation",
                    JsonUtil.add(
                            JsonUtil.multiply(
                                    rotation,
                                    JsonUtil.asArray(gson, "[1, -1, -1]")),
                            JsonUtil.asArray(gson, "[0, 0, 20]")));
        }

        if (old.has("translation")) {
            JsonArray translation = newObject.remove("translation").getAsJsonArray();
            newObject.add("translation",
                    JsonUtil.add(
                            JsonUtil.multiply(
                                    translation,
                                    JsonUtil.asArray(gson, "[1, 1, -1]")),
                            JsonUtil.asArray(gson, "[0, 2.75, -3]")));
        }

        // For keeping order
        if (old.has("scale")) {
            JsonArray scale = newObject.remove("scale").getAsJsonArray();
            newObject.add("scale", scale);
        }

        return newObject;
    }
}
