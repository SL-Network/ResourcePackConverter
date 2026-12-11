package com.agentdid127.resourcepack.backwards.impl;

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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public class ModelConverter extends Converter {
    private final int to;
    private final int from;

    private Pack pack;

    public ModelConverter(PackConverter packConverter, int from, int to) {
        super(packConverter);
        this.from = from;
        this.to = to;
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
        Path models = pack.getWorkingPath().resolve("assets/minecraft/models".replace("/", File.separator));
        if (models.toFile().exists()) {
            findFiles(models);
        }
        // 1.21.4+ item definitions live in assets/minecraft/items, not models/.
        if (to < Util.getVersionProtocol(packConverter.getGson(), "1.21.4")
                && from >= Util.getVersionProtocol(packConverter.getGson(), "1.21.4")) {
            Path itemDefs = pack.getWorkingPath().resolve("assets/minecraft/items".replace("/", File.separator));
            if (itemDefs.toFile().exists()) {
                remapModelJson(itemDefs);
            }
        }
    }

    /**
     * Recursively finds files with Path path and runs remapModelJson
     *
     * @param path
     * @throws IOException
     */
    protected void findFiles(Path path) throws IOException {
        File directory = path.toFile();
        for (File file : Objects.requireNonNull(directory.listFiles())) {
            if (!file.isDirectory())
                continue;
            remapModelJson(file.toPath());
            findFiles(file.toPath());
        }
    }

    /**
     * Updates model Json to newer versions
     *
     * @param models Model path
     * @throws IOException
     */
    protected void remapModelJson(Path models) throws IOException {
        if (!models.toFile().exists()) {
            return;
        }
        Files.list(models)
                .filter(path1 -> path1.toString().endsWith(".json"))
                .forEach(model -> {
                    try {
                        JsonObject jsonObject;
                        if (JsonUtil.readJson(packConverter.getGson(), model) != null
                                && JsonUtil.readJson(packConverter.getGson(), model).isJsonObject())
                            jsonObject = JsonUtil.readJson(packConverter.getGson(), model);
                        else {
                            Logger.debug("Could not convert model: " + model.getFileName());
                            Logger.addTab();
                            if (JsonUtil.readJson(packConverter.getGson(), model) == null)
                                Logger.debug("Check for Syntax Errors in file.");
                            else
                                Logger.debug("File is not JSON Object.");
                            Logger.subTab();
                            return;
                        }

                        if (to < Util.getVersionProtocol(packConverter.getGson(), "1.21.4")
                                && from >= Util.getVersionProtocol(packConverter.getGson(), "1.21.4")) {
                            // Check for new overrides
                            if (jsonObject.has("model") && jsonObject.get("model").isJsonObject()) {
                                JsonObject modelJson = jsonObject.get("model").getAsJsonObject();
                                // Convert damages, and model data

                                if (isDamageModel(modelJson)) {
                                    JsonObject converted = createDamageModel(modelJson, model);
                                    if (converted != null) {
                                        jsonObject = converted;
                                    }
                                } else if (isCustomModelData(modelJson)) {
                                    JsonObject converted = createCustomModelData(modelJson, model);
                                    if (converted != null) {
                                        jsonObject = converted;
                                    }
                                }
                            }
                        }

                        // Parent Stuff
                        if (jsonObject.has("parent")) {
                            // Change parent to lowercase
                            for (Map.Entry<String, JsonElement> entry : jsonObject.entrySet()) {
                                if (entry.getKey().equals("parent")) {
                                    String parent = entry.getValue().getAsString().toLowerCase();
                                    jsonObject.addProperty(entry.getKey(), getParent(parent));
                                }
                            }

                            if (from >= Util.getVersionProtocol(packConverter.getGson(), "1.9")
                                    && to < Util.getVersionProtocol(packConverter.getGson(), "1.9")) {
                                jsonObject = mergeParent(models, jsonObject, jsonObject.get("parent").getAsString());
                            }
                        }

                        // GUI light system for 1.15.2
                        if (to < Util.getVersionProtocol(packConverter.getGson(), "1.15.2")) {
                            jsonObject.remove("gui_light");
                        }

                        // minify the json so we can replace spaces in paths easily
                        // TODO Improvement: handle this in a cleaner way?

                        // handle the remapping of textures, for models that use default texture names
                        if (jsonObject.has("textures") && jsonObject.get("textures").isJsonObject()) {
                            NameConverter nameConverter = packConverter.getConverter(NameConverter.class);
                            JsonObject initialTextureObject = jsonObject.getAsJsonObject("textures");
                            JsonObject textureObject = initialTextureObject.deepCopy();
                            for (Map.Entry<String, JsonElement> entry : initialTextureObject.entrySet()) {
                                String value = entry.getValue().getAsString();
                                textureObject.remove(entry.getKey());

                                if (to < Util.getVersionProtocol(packConverter.getGson(), "1.19.3")
                                        && from >= Util.getVersionProtocol(packConverter.getGson(), "1.19.3")) {
                                    value = value.replaceAll("minecraft:", "");
                                }
                                // 1.19 Mappings
                                if (to < Util.getVersionProtocol(packConverter.getGson(), "1.19"))
                                    if (value.startsWith("block/"))
                                        value = "block/" + nameConverter.getBlockMapping19()
                                                .remap(value.substring("block/".length())).toLowerCase()
                                                .replaceAll("[()]", "");
                                value = value.toLowerCase().replaceAll("[()]", "");

                                // 1.17 Mappings
                                if (to < Util.getVersionProtocol(packConverter.getGson(), "1.17")) {
                                    if (value.startsWith("block/"))
                                        value = "block/" + nameConverter.getBlockMapping17()
                                                .remap(value.substring("block/".length())).toLowerCase()
                                                .replaceAll("[()]", "");
                                    else if (value.startsWith("item/"))
                                        value = "item/" + nameConverter.getItemMapping17()
                                                .remap(value.substring("item/".length())).toLowerCase()
                                                .replaceAll("[()]", "");
                                    value = value.toLowerCase().replaceAll("[()]", "");
                                }

                                // 1.14 Mappings
                                if (to < Util.getVersionProtocol(packConverter.getGson(), "1.14"))
                                    if (value.startsWith("block/"))
                                        value = "block/"
                                                + nameConverter.getNewBlockMapping()
                                                .remap(value.substring("block/".length()));

                                // Dyes
                                if (value.startsWith("item/") && value.contains("dye"))
                                    if (to < Util.getVersionProtocol(packConverter.getGson(), "1.14"))
                                        value = "item/"
                                                + nameConverter.getNewItemMapping()
                                                .remap(value.substring("item/".length()));

                                // 1.13 Mappings
                                if (to < Util.getVersionProtocol(packConverter.getGson(), "1.13")) {
                                    if (value.startsWith("block/")) {
                                        List<String> same = Arrays.asList("snow");
                                        String remap = nameConverter.getBlockMapping()
                                                .remap(value.substring("block/".length())).toLowerCase()
                                                .replaceAll("[()]", "");
                                        for (String s : same) {
                                            if (s.equals(value.substring("block/".length()))) {
                                                remap = s;
                                            }
                                        }
                                        value = "blocks/" + remap;
                                    } else if (value.startsWith("item/"))
                                        value = "items/" + nameConverter.getItemMapping()
                                                .remap(value.substring("item/".length())).toLowerCase()
                                                .replaceAll("[()]", "");
                                    else
                                        value = value.toLowerCase().replaceAll("[()]", "");
                                }

                                if (!textureObject.has(entry.getKey()))
                                    textureObject.addProperty(entry.getKey(), value);
                            }

                            jsonObject.remove("textures");
                            jsonObject.add("textures", textureObject);
                        }

                        // fix display settings for packs for 1.8
                        if (jsonObject.has("display") && from > Util.getVersionProtocol(packConverter.getGson(), "1.8")
                                && to == Util.getVersionProtocol(packConverter.getGson(), "1.8")) {
                            JsonElement display = jsonObject.remove("display");

                            if (display.isJsonObject()) {
                                jsonObject.add("display",
                                        updateDisplay(packConverter.getGson(), display.getAsJsonObject()));
                            }
                        }

                        if (jsonObject.has("overrides")) {
                            for (Map.Entry<String, JsonElement> entry : jsonObject.entrySet()) {
                                if (entry.getKey().equals("overrides")) {
                                    JsonArray overrides = jsonObject.get("overrides").getAsJsonArray();
                                    JsonArray overrides2 = new JsonArray();
                                    for (int i = 0; i < overrides.size(); i++) {
                                        JsonObject object = overrides.get(i).getAsJsonObject();
                                        for (Map.Entry<String, JsonElement> json : object.entrySet()) {
                                            if (json.getKey().equals("model"))
                                                object.addProperty(json.getKey(),
                                                        json.getValue().getAsString().replaceAll("[()]", ""));
                                            else
                                                object.add(json.getKey(), json.getValue());
                                        }
                                        overrides2.add(object);
                                    }
                                    jsonObject.add(entry.getKey(), overrides2);
                                }
                            }
                        }

                        if (!JsonUtil.readJson(packConverter.getGson(), model).equals(jsonObject)) {
                            Logger.debug("Updating Model: " + model.getFileName());
                            // Only 1.21.4 item-definition files move into models/item.
                            // Rewriting every changed model (block/web/corner_0.json and
                            // the like) into models/item/<filename> deletes the file the
                            // blockstate still references.
                            String modelPath = model.toString().replace('\\', '/');
                            boolean itemDefinition = modelPath.contains("/items/");
                            if (itemDefinition
                                    && to < Util.getVersionProtocol(packConverter.getGson(), "1.21.4")
                                    && from >= Util.getVersionProtocol(packConverter.getGson(), "1.21.4")) {
                                Path itemsPath = pack.getWorkingPath().resolve("assets/minecraft/models/item".replace("/", File.separator));
                                if (!itemsPath.toFile().exists()) {
                                    itemsPath.toFile().mkdirs();
                                }
                                Path dest = itemsPath.resolve(model.toFile().getName());
                                if (!dest.equals(model) && dest.toFile().exists()) {
                                    Files.delete(model);
                                } else {
                                    JsonUtil.writeJson(packConverter.getGson(), dest, jsonObject);
                                    if (!dest.equals(model)) {
                                        Files.delete(model);
                                    }
                                }
                            } else {
                                JsonUtil.writeJson(packConverter.getGson(), model, jsonObject);
                            }
                        }
                    } catch (IOException e) {
                        throw Util.propagate(e);
                    }
                });
    }

    private String getParent(String parent) {
        parent = parent.replace(" ", "_");

        // Get block/item parents renamed
        if (from >= Util.getVersionProtocol(packConverter.getGson(), "1.19.3")
                && to < Util.getVersionProtocol(packConverter.getGson(), "1.19.3"))
            parent = parent.replaceAll("minecraft:", "");

        if (from >= Util.getVersionProtocol(packConverter.getGson(), "1.19")
                && to < Util.getVersionProtocol(packConverter.getGson(), "1.19"))
            if (parent.startsWith("block/"))
                parent = setParent("block/", "/backwards/blocks.json", parent, "1_19");

        if (from >= Util.getVersionProtocol(packConverter.getGson(), "1.17")
                && to < Util.getVersionProtocol(packConverter.getGson(), "1.17")) {
            if (parent.startsWith("block/"))
                parent = setParent("block/", "/backwards/blocks.json", parent, "1_17");
            if (parent.startsWith("item/"))
                parent = setParent("item/", "/backwards/items.json", parent, "1_17");
        }

        if (from >= Util.getVersionProtocol(packConverter.getGson(), "1.14")
                && to < Util.getVersionProtocol(packConverter.getGson(), "1.14")) {
            if (parent.startsWith("block/"))
                parent = setParent("block/", "/backwards/blocks.json", parent, "1_14");
            if (parent.startsWith("item/"))
                parent = setParent("item/", "/backwards/items.json", parent, "1_14");
        }

        if (from >= Util.getVersionProtocol(packConverter.getGson(), "1.13")
                && to < Util.getVersionProtocol(packConverter.getGson(), "1.13")) {

            if (parent.startsWith("block/"))
                parent = setParent("block/", "/backwards/blocks.json", parent, "1_13");
            if (parent.startsWith("item/"))
                parent = setParent("item/", "/backwards/items.json", parent, "1_13");

        }
        return parent;
    }

    protected JsonObject mergeParent(Path models, JsonObject current, String parent) {
        JsonObject jsonObject = current.deepCopy();
        if (parent == null || !models.resolve(parent + ".json").toFile().exists())
            return jsonObject;

        if (!current.has("parent"))
            return jsonObject;

        Path parentPath = models.resolve(parent + ".json");
        try {
            JsonObject parentObj = JsonUtil.readJson(packConverter.getGson(), parentPath);
            if (parentObj != null) {
                jsonObject.remove("parent");
                if (parentObj.has("parent")) {
                    String parentStr = parentObj.get("parent").getAsString();
                    String parentVal = parentStr == null ? null : getParent(parentStr);
                    jsonObject = mergeParent(models, parentObj, parentVal);
                }

                if (!jsonObject.has("elements") && current.has("elements"))
                    jsonObject.add("elements", current.get("elements"));

                if (!jsonObject.has("elements") && parentObj.has("elements"))
                    jsonObject.add("elements", parentObj.get("elements"));

                if (!jsonObject.has("display") && parentObj.has("display"))
                    jsonObject.add("display", parentObj.get("display"));

                JsonObject textures = new JsonObject();
                if (jsonObject.has("textures"))
                    textures = jsonObject.remove("textures").getAsJsonObject();

                if (current.has("textures")) {
                    for (String s : current.get("textures").getAsJsonObject().keySet())
                        if (!textures.has(s))
                            textures.add(s, current.get("textures").getAsJsonObject().get(s));
                }

                if (parentObj.has("textures")) {
                    JsonObject parentTextures = parentObj.get("textures").getAsJsonObject();
                    for (String s : parentTextures.keySet())
                        if (!textures.has(s))
                            textures.add(s, parentTextures.get(s));
                }

                for (int i = 0; i < 5; i++) {
                    JsonObject textures2 = new JsonObject();
                    for (String s : textures.keySet()) {
                        if (textures.get(s).getAsString().startsWith("#") &&
                                textures.has(textures.get(s).getAsString().substring(1))) {
                            textures2.add(s,
                                    textures.get(textures.get(s).getAsString().substring(1)));
                        } else {
                            textures2.add(s, textures.get(s));
                        }
                    }
                    textures = textures2;
                }

                if (textures.keySet().size() > 0)
                    jsonObject.add("textures", textures);
            }
        } catch (IOException e) {
        }

        return jsonObject;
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
        String parent2 = parent.replace(prefix, "");
        JsonObject file = JsonUtil.readJsonResource(packConverter.getGson(), path).getAsJsonObject(item);
        if (file == null) {
            Logger.debug("Prefix Failed on: " + parent);
            return "";
        }
        return file.has(parent2) ? prefix + file.get(parent2).getAsString() : parent;
    }

    protected static JsonObject updateDisplay(Gson gson, JsonObject display) {
        JsonObject defaults = JsonUtil.readJsonResource(gson, "/backwards/display.json");
        if (display == null)
            return defaults.deepCopy();

        // First Person
        boolean found = false;
        JsonObject firstPerson = defaults.get("firstperson").getAsJsonObject().deepCopy();
        if (display.has("firstperson_righthand")) {
            firstPerson = updateDisplayFirstPerson(gson, display.remove("firstperson_righthand").getAsJsonObject());
            found = true;
        }
        if (display.has("firstperson_lefthand")) {
            JsonObject firstPersonLeft = display.remove("firstperson_lefthand").getAsJsonObject();
            if (!found) {
                firstPerson = updateDisplayFirstPerson(gson, getLeftHand(gson, firstPersonLeft));
            }
        }
        display.remove("firstperson");
        display.add("firstperson", firstPerson);

        // Third Person
        found = false;
        JsonObject thirdPerson = defaults.get("thirdperson").getAsJsonObject().deepCopy();
        if (display.has("thirdperson_righthand")) {
            thirdPerson = updateDisplayThirdPerson(gson, display.remove("thirdperson_righthand").getAsJsonObject());
            found = true;
        }
        if (display.has("thirdperson_lefthand")) {
            JsonObject thirdPersonLeft = display.remove("thirdperson_lefthand").getAsJsonObject();
            if (!found) {
                thirdPerson = updateDisplayThirdPerson(gson, getLeftHand(gson, thirdPersonLeft));
            }
        }
        display.remove("thirdperson");
        display.add("thirdperson", thirdPerson);

        if (display.has("ground")) {
            display.remove("ground");
        }

        if (display.has("head")) {
            display.remove("head");
        }

        return display;
    }

    private static JsonObject getLeftHand(Gson gson, JsonObject old) {
        JsonObject newObject = old.deepCopy();
        if (old.has("rotation")) {
            JsonArray oldRotation = newObject.remove("rotation").getAsJsonArray();
            JsonArray rotation = new JsonArray();
            rotation.add(oldRotation.get(0).getAsNumber());
            rotation.add(0 - oldRotation.get(1).getAsDouble());
            rotation.add(0 - oldRotation.get(2).getAsDouble());
            newObject.add("rotation",
                    rotation);
        }

        return newObject;
    }

    private static JsonObject updateDisplayFirstPerson(Gson gson, JsonObject old) {
        JsonObject newObject = old.deepCopy();
        if (old.has("rotation")) {
            JsonArray rotation = newObject.remove("rotation").getAsJsonArray();
            newObject.add("rotation",
                    JsonUtil.subtract(
                            rotation,
                            JsonUtil.asArray(gson, "[0, 45, 0]")));
        }

        if (old.has("translation")) {
            JsonArray translation = newObject.remove("translation").getAsJsonArray();
            newObject.add("translation",
                    JsonUtil.add(
                            JsonUtil.divide(
                                    JsonUtil.subtract(
                                            translation,
                                            JsonUtil.asArray(gson, "[1.13, 3.2, 1.13]")),
                                    JsonUtil.asArray(gson, "[0.4, 0.4, 0.4]")),
                            JsonUtil.asArray(gson, "[0, 4, 2]")));

        }

        if (old.has("scale")) {
            JsonArray scale = newObject.remove("scale").getAsJsonArray();
            newObject.add("scale",
                    JsonUtil.divide(
                            scale,
                            JsonUtil.asArray(gson, "[0.4, 0.4, 0.4]")));
        }

        return newObject;
    }

    private static JsonObject updateDisplayThirdPerson(Gson gson, JsonObject old) {
        JsonObject newObject = old.deepCopy();
        if (old.has("rotation")) {
            JsonArray rotation = newObject.remove("rotation").getAsJsonArray();
            newObject.add("rotation",
                    JsonUtil.divide(
                            JsonUtil.subtract(
                                    rotation,
                                    JsonUtil.asArray(gson, "[0, 0, 20]")),
                            JsonUtil.asArray(gson, "[1, -1, -1]")));
        }

        if (old.has("translation")) {
            JsonArray translation = newObject.remove("translation").getAsJsonArray();
            newObject.add("translation",
                    JsonUtil.divide(
                            JsonUtil.subtract(
                                    translation,
                                    JsonUtil.asArray(gson, "[0, 2.75, -3]")),
                            JsonUtil.asArray(gson, "[1, 1, -1]")));
        }

        // For keeping order
        if (old.has("scale")) {
            JsonArray scale = newObject.remove("scale").getAsJsonArray();
            newObject.add("scale", scale);
        }

        return newObject;
    }


    private JsonObject createDamageModel(JsonObject modelNew, Path original) throws IOException {
        return createOverrideModel(modelNew, "damage");
    }

    private JsonObject createCustomModelData(JsonObject modelNew, Path original) throws IOException {
        return createOverrideModel(modelNew, "custom_model_data");
    }

    /**
     * 1.21.4 range_dispatch → legacy overrides. The fallback model id is the parent,
     * not a texture path, and each entry's nested {@code model.model} is the override.
     */
    private JsonObject createOverrideModel(JsonObject modelNew, String predicateName) {
        if (modelNew == null || !modelNew.has("entries") || !modelNew.get("entries").isJsonArray()) {
            return null;
        }
        JsonObject out = new JsonObject();
        out.addProperty("parent", fallbackModelId(modelNew));
        JsonArray overrides = new JsonArray();
        for (JsonElement entry : modelNew.get("entries").getAsJsonArray()) {
            if (!entry.isJsonObject()) {
                continue;
            }
            JsonObject object = entry.getAsJsonObject();
            if (!object.has("threshold") || !object.has("model")) {
                continue;
            }
            String overrideModel = extractModelId(object.get("model"));
            if (overrideModel == null) {
                continue;
            }
            JsonObject override = new JsonObject();
            override.addProperty("model", overrideModel);
            JsonObject predicate = new JsonObject();
            predicate.addProperty(predicateName, object.get("threshold").getAsDouble());
            override.add("predicate", predicate);
            overrides.add(override);
        }
        out.add("overrides", overrides);
        return out;
    }

    private String fallbackModelId(JsonObject modelNew) {
        if (modelNew.has("fallback")) {
            String id = extractModelId(modelNew.get("fallback"));
            if (id != null) {
                return id;
            }
        }
        return "item/generated";
    }

    private String extractModelId(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            return stripNamespace(element.getAsString());
        }
        if (!element.isJsonObject()) {
            return null;
        }
        JsonObject object = element.getAsJsonObject();
        if (object.has("model")) {
            return extractModelId(object.get("model"));
        }
        return null;
    }

    private static String stripNamespace(String id) {
        if (id == null) {
            return null;
        }
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    private boolean isDamageModel(JsonObject model) {
        return propertyIs(model, "damage");
    }

    private boolean isCustomModelData(JsonObject model) {
        return propertyIs(model, "custom_model_data");
    }

    private boolean propertyIs(JsonObject model, String name) {
        if (model == null || !model.has("property") || !model.get("property").isJsonPrimitive()) {
            return false;
        }
        String property = model.get("property").getAsString();
        return name.equals(property) || ("minecraft:" + name).equals(property);
    }
}