package com.agentdid127.resourcepack.forwards.impl.v1_21.textures;

import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.JsonUtil;
import com.agentdid127.resourcepack.library.utilities.Logger;
import com.agentdid127.resourcepack.library.utilities.ReviewFindings;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// https://www.minecraft.net/en-us/article/minecraft-java-edition-1-21-2
public class PostEffectShadersConverter1_21_2 extends Converter {
    private static final Map<String, String> MAPPING = new HashMap<>();

    static {
        // TODO/NOTE: There could be more?
        MAPPING.put("largeBlur", "large_blur");
        MAPPING.put("smallBlur", "small_blur");
        MAPPING.put("itemEntity", "item_entity");
    }

    public PostEffectShadersConverter1_21_2(PackConverter packConverter) {
        super(packConverter);
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        return from <= Util.getVersionProtocol(gson, "1.21.1") && to >= Util.getVersionProtocol(gson, "1.21.2");
    }

    @Override
    public void convert(Pack pack) throws IOException {
        Path minecraftPath = pack.getWorkingPath().resolve("assets/minecraft".replace("/", File.separator));
        Path shadersPath = minecraftPath.resolve("shaders");
        Path shadersPostPath = shadersPath.resolve("post");
        if (!shadersPostPath.toFile().exists()) {
            return;
        }

        Logger.addTab();
        Path postEffectPath = minecraftPath.resolve("post_effect");
        if (postEffectPath.toFile().exists()) {
            // TODO: Should we merge directories?
            postEffectPath.toFile().delete();
        }
        Files.move(shadersPostPath, postEffectPath);

        // Update shaders
        // TODO: Determind if legacy post-effect & ignore it/delete it
        List<String> packPrograms = new ArrayList<>();
        List<String> removedChains = new ArrayList<>();
        Path shadersProgramPath = shadersPath.resolve("program");
        try (Stream<Path> pathStream = Files.list(postEffectPath).filter(file -> file.toString().endsWith(".json"))) {
            pathStream.forEach(file -> {
                try {
                    JsonObject json = JsonUtil.readJson(packConverter.getGson(), file);

                    // Targets
                    if (json.has("targets") && json.get("targets").isJsonArray()) {
                        JsonObject targets = new JsonObject();
                        JsonArray targetElements = json.remove("targets").getAsJsonArray();
                        for (JsonElement element : targetElements) {
                            if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                                String target = element.getAsString();
                                targets.add(MAPPING.getOrDefault(target, target), new JsonObject());
                            } else if (element.isJsonObject()) {
                                JsonObject object = element.getAsJsonObject();
                                if (object.has("name")) {
                                    String name = object.remove("name").getAsString();
                                    targets.add(name, object);
                                }
                            }
                        }
                        json.add("targets", targets);
                    }

                    // Passes
                    boolean broken = false;
                    List<String> filePrograms = new ArrayList<>();
                    if (json.has("passes") && json.get("passes").isJsonArray()) {
                        JsonArray passes = new JsonArray();
                        JsonArray passesElements = json.remove("passes").getAsJsonArray();
                        for (JsonObject object : passesElements.asList().stream().map(JsonElement::getAsJsonObject).collect(Collectors.toList())) {
                            String passName = object.has("name") && object.get("name").isJsonPrimitive()
                                    ? object.get("name").getAsString() : null;
                            boolean packProgram = passName != null && programExists(shadersProgramPath, passName);
                            if (packProgram && !programSourcesPresent(shadersProgramPath, passName)) {
                                broken = true;
                            } else if (packProgram) {
                                filePrograms.add(passName);
                            }
                            passes.add(this.remapPass(object, packProgram && !broken));
                        }
                        json.add("passes", passes);
                    }

                    if (broken) {
                        Files.deleteIfExists(file);
                        removedChains.add("post_effect/" + file.getFileName());
                        Logger.log("Removed " + file.getFileName()
                                + " — a pass program references a shader this target does not have");
                    } else {
                        packPrograms.addAll(filePrograms);
                        JsonUtil.writeJson(this.packConverter.getGson(), file, json);
                        Logger.debug("Saving updated post-effect shader \"" + file + "\"");
                    }
                } catch (Exception e) {
                    Logger.debug("Failed to update post-effect shader \"" + file + "\": " + e.getMessage());
                }
            });
        } catch (Exception e) {
            Logger.debug("Failed to update shader, unable to open file stream.");
        }

        if (!packPrograms.isEmpty()) {
            if (!shadersPostPath.toFile().exists()) {
                shadersPostPath.toFile().mkdirs();
            }
            for (String program : packPrograms) {
                moveProgram(shadersProgramPath, shadersPostPath, program);
            }
        }
        if (!removedChains.isEmpty()) {
            ReviewFindings.append(pack.getWorkingPath(), packConverter.getGson(),
                    Collections.singletonList(ReviewFindings.finding(
                            "post_effect_chain_removed",
                            "Removed a post-effect chain that referenced a shader the target does not ship. "
                                    + "Vanilla post effects are used instead.",
                            removedChains)));
        }

        Logger.subTab();
    }

    /**
     * A program json that names a vertex or fragment file the pack does not contain
     * cannot be moved onto {@code shaders/post}: 1.21.2 no longer finds the old
     * vanilla {@code shaders/program} fallback (for example {@code sobel.vsh}).
     */
    private static boolean programSourcesPresent(Path shadersProgramPath, String name) {
        Path jsonPath = shadersProgramPath.resolve(name + ".json");
        if (!Files.isRegularFile(jsonPath)) {
            return true;
        }
        try {
            JsonObject json = JsonUtil.readJson(new Gson(), jsonPath);
            if (json == null) {
                return false;
            }
            if (!shaderFilePresent(shadersProgramPath, json, "vertex", ".vsh")) {
                return false;
            }
            return shaderFilePresent(shadersProgramPath, json, "fragment", ".fsh");
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean shaderFilePresent(Path dir, JsonObject json, String key, String extension) {
        if (!json.has(key) || !json.get(key).isJsonPrimitive()) {
            return true;
        }
        String shader = json.get(key).getAsString();
        int colon = shader.indexOf(':');
        if (colon >= 0) {
            shader = shader.substring(colon + 1);
        }
        return Files.exists(dir.resolve(shader + extension)) || Files.exists(dir.resolve(shader + ".glsl"));
    }

    /**
     * A pass is a pack program only when shaders/program contains that name.
     * Vanilla passes stay on {@code post/<name>} without moving files that are not there.
     */
    private static boolean programExists(Path shadersProgramPath, String name) {
        if (shadersProgramPath == null || !Files.isDirectory(shadersProgramPath) || name == null || name.isEmpty()) {
            return false;
        }
        return Files.exists(shadersProgramPath.resolve(name + ".json"))
                || Files.exists(shadersProgramPath.resolve(name + ".fsh"))
                || Files.exists(shadersProgramPath.resolve(name + ".vsh"));
    }

    private static void moveProgram(Path fromDir, Path toDir, String name) {
        for (String suffix : new String[] {".json", ".fsh", ".vsh", ".glsl"}) {
            Path from = fromDir.resolve(name + suffix);
            if (!Files.exists(from)) {
                continue;
            }
            try {
                Files.move(from, toDir.resolve(name + suffix));
                Logger.debug("Moved post program " + from.getFileName() + " next to shaders/post");
            } catch (IOException e) {
                Logger.debug("Failed to move post program " + from.getFileName());
            }
        }
    }

    private String fixNamespace(String name) {
        // TODO: Fix for other namespaces
        if (!name.startsWith("minecraft:")) {
            return "minecraft:" + name;
        } else {
            return name;
        }
    }

    private JsonObject remapPass(JsonObject object, boolean packProgram) {
        JsonObject pass = object.deepCopy();
        if (pass.has("name")) {
            String name = pass.remove("name").getAsString();
            // Pack programs are moved under shaders/post. Vanilla passes keep post/<name>,
            // which is where 1.21.2 looks them up. A name with no file is not retargeted
            // away from that vanilla id.
            pass.addProperty("program", fixNamespace("post/" + name));
            if (!packProgram) {
                Logger.debug("Post pass \"" + name + "\" has no pack program; leaving vanilla post/" + name);
            }
        }

        if (pass.has("intarget")) {
            String inTarget = pass.remove("intarget").getAsString();
            JsonObject inputObject = new JsonObject();
            inputObject.addProperty("sampler_name", "In");
            inputObject.addProperty("target", fixNamespace(MAPPING.getOrDefault(inTarget, inTarget)));
            if (pass.has("use_linear_filter") && pass.get("use_linear_filter").isJsonPrimitive()) {
                inputObject.addProperty("bilinear", pass.remove("use_linear_filter").getAsBoolean());
            }

            JsonArray inputs = new JsonArray();
            inputs.add(inputObject);
            pass.add("inputs", inputs);
        } else if (pass.has("use_linear_filter")) {
            pass.remove("use_linear_filter"); // TODO/NOTE: ? If this is a thing, idk what to do with it
        }

        if (pass.has("auxtargets")) {
            JsonArray inputs;
            if (pass.has("inputs")) {
                inputs = pass.remove("inputs").getAsJsonArray();
            } else {
                inputs = new JsonArray();
            }

            JsonArray auxTargets = pass.remove("auxtargets").getAsJsonArray();
            for (JsonObject target : auxTargets.asList().stream().map(JsonElement::getAsJsonObject).collect(Collectors.toList())) {
                JsonObject newTarget = target.deepCopy();
                if (newTarget.has("name")) {
                    String name = newTarget.remove("name").getAsString();
                    newTarget.addProperty("sampler_name", name);
                }

                if (newTarget.has("id")) {
                    String id = newTarget.remove("id").getAsString();
                    if (id.endsWith(":depth")) {
                        newTarget.add("use_depth_buffer", new JsonPrimitive(true));
                        id = id.substring(0, id.length() - ":depth".length());
                    }
                    newTarget.addProperty("target", fixNamespace(MAPPING.getOrDefault(id, id)));
                }

                inputs.add(newTarget);
            }

            pass.add("inputs", inputs);
        }

        if (pass.has("outtarget")) {
            String outTarget = pass.remove("outtarget").getAsString();
            pass.addProperty("output", MAPPING.getOrDefault(outTarget, outTarget));
        }

        return pass;
    }
}
