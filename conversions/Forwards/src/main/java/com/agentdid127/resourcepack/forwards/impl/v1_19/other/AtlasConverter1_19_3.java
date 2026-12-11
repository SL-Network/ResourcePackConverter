package com.agentdid127.resourcepack.forwards.impl.v1_19.other;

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
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Ensures assets/minecraft/atlases/blocks.json covers pack texture directories for
 * every target that uses the blocks atlas (1.19.3+), not only the 1.19.2 crossing.
 * Directory sources are namespace-agnostic (source "npc" stitches every namespace's
 * textures/npc). Scans all assets/&lt;ns&gt;/textures so custom namespaces (demo, tsf)
 * get coverage for paths outside textures/block and textures/item.
 *
 * <p>Vanilla already stitches {@code block/} and {@code item/}. Those are written
 * when this converter creates the file, and skipped when merging into a pack that
 * already has {@code blocks.json}, so custom directories are added without
 * duplicating vanilla sprites. {@code paletted_permutations} is removed when the
 * target is 1.19.3 or older: that source type fails the whole atlas file there.
 *
 * <p>A directory source is recursive and also stitches vanilla files. Parents such as
 * {@code entity} therefore duplicate sprites vanilla already puts on banner, shield,
 * chest, shulker, and (later) decorated-pot / mob-effect atlases. Those directories are
 * omitted; safe children stay. Loose PNGs that were only covered by a dropped parent
 * become {@code single} sources.
 */
public class AtlasConverter1_19_3 extends Converter {
    private final int to;
    private final Set<String> directorySources = new LinkedHashSet<>();
    private final Set<String> singleSources = new LinkedHashSet<>();

    public AtlasConverter1_19_3(PackConverter packConverter, int to) {
        super(packConverter);
        this.to = to;
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        return to >= Util.getVersionProtocol(gson, "1.19.3");
    }

    @Override
    public void convert(Pack pack) throws IOException {
        directorySources.clear();
        singleSources.clear();

        Path assetsPath = pack.getWorkingPath().resolve("assets");
        if (!Files.isDirectory(assetsPath)) {
            return;
        }

        File[] namespaces = assetsPath.toFile().listFiles();
        if (namespaces == null) {
            return;
        }

        for (File nsDir : namespaces) {
            if (!nsDir.isDirectory()) {
                continue;
            }
            Path texturesPath = nsDir.toPath().resolve("textures");
            if (!Files.isDirectory(texturesPath)) {
                continue;
            }
            scanTextureRoot(texturesPath);
        }

        if (directorySources.isEmpty() && singleSources.isEmpty()) {
            stripExistingUnsupported(pack);
            return;
        }

        Path atlasesPath = pack.getWorkingPath().resolve("assets/minecraft/atlases".replace("/", File.separator));
        if (!Files.exists(atlasesPath)) {
            Files.createDirectories(atlasesPath);
        }

        JsonArray sources = new JsonArray();
        for (String dir : directorySources) {
            sources.add(directorySource(dir));
        }
        for (String resource : singleSources) {
            sources.add(singleSource(resource));
        }
        sources = excludeReservedSources(pack.getWorkingPath(), packConverter.getGson(), to, sources);
        stripUnsupportedSources(packConverter.getGson(), to, sources);
        if (sources.isEmpty()) {
            return;
        }

        Path output = atlasesPath.resolve("blocks.json");
        if (!Files.exists(output)) {
            JsonObject out = new JsonObject();
            out.add("sources", sources);
            JsonUtil.writeJson(packConverter.getGson(), output, out);
            return;
        }

        JsonObject existing = JsonUtil.readJson(packConverter.getGson(), output);
        if (existing == null || !existing.has("sources") || !existing.get("sources").isJsonArray()) {
            JsonObject out = new JsonObject();
            out.add("sources", sources);
            JsonUtil.writeJson(packConverter.getGson(), output, out);
            return;
        }
        JsonArray merged = existing.getAsJsonArray("sources");
        int before = merged.size();
        stripUnsupportedSources(packConverter.getGson(), to, merged);
        boolean changed = merged.size() != before;
        for (JsonElement element : sources) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject candidate = element.getAsJsonObject();
            if (isVanillaDefaultDirectory(candidate)) {
                continue;
            }
            if (!coveredBy(merged, candidate)) {
                merged.add(candidate);
                changed = true;
            }
        }
        JsonArray excluded = excludeReservedSources(pack.getWorkingPath(), packConverter.getGson(), to, merged);
        if (changed || !excluded.equals(merged)) {
            existing.add("sources", excluded);
            JsonUtil.writeJson(packConverter.getGson(), output, existing);
            Logger.debug("Merged pack texture directories into blocks.json");
        }
    }

    /** A pack with no extra textures can still ship an atlas the target rejects. */
    private void stripExistingUnsupported(Pack pack) throws IOException {
        Path output = pack.getWorkingPath().resolve(
                "assets/minecraft/atlases/blocks.json".replace("/", File.separator));
        if (!Files.isRegularFile(output)) {
            return;
        }
        JsonObject existing = JsonUtil.readJson(packConverter.getGson(), output);
        if (existing == null || !existing.has("sources") || !existing.get("sources").isJsonArray()) {
            return;
        }
        JsonArray merged = existing.getAsJsonArray("sources");
        int before = merged.size();
        stripUnsupportedSources(packConverter.getGson(), to, merged);
        if (merged.size() != before) {
            existing.add("sources", merged);
            JsonUtil.writeJson(packConverter.getGson(), output, existing);
        }
    }

    /**
     * {@code paletted_permutations} is not a 1.19.3 atlas source. Leaving it in
     * the file makes the client reject the whole atlas.
     */
    private static void stripUnsupportedSources(Gson gson, int to, JsonArray sources) {
        if (to > Util.getVersionProtocol(gson, "1.19.3")) {
            return;
        }
        for (int i = sources.size() - 1; i >= 0; i--) {
            JsonElement element = sources.get(i);
            if (!element.isJsonObject()) {
                continue;
            }
            if ("paletted_permutations".equals(sourceType(element.getAsJsonObject()))) {
                sources.remove(i);
            }
        }
    }

    /** Vanilla already stitches these. Adding them again duplicates every sprite. */
    private static boolean isVanillaDefaultDirectory(JsonObject source) {
        if (!isDirectory(source)) {
            return false;
        }
        String dir = directoryPath(source);
        return "block".equals(dir) || "item".equals(dir);
    }

    private static boolean coveredBy(JsonArray existing, JsonObject candidate) {
        if (isDirectory(candidate)) {
            String dir = directoryPath(candidate);
            if (dir.isEmpty()) {
                return false;
            }
            for (JsonElement element : existing) {
                if (!element.isJsonObject() || !isDirectory(element.getAsJsonObject())) {
                    continue;
                }
                String have = directoryPath(element.getAsJsonObject());
                if (have.isEmpty()) {
                    continue;
                }
                if (dir.equals(have) || dir.startsWith(have + "/")) {
                    return true;
                }
            }
            return false;
        }
        if (isSingle(candidate)) {
            if (containsEquivalentSingle(existing, candidate)) {
                return true;
            }
            String path = singlePath(candidate);
            if (path == null) {
                return false;
            }
            for (JsonElement element : existing) {
                if (!element.isJsonObject() || !isDirectory(element.getAsJsonObject())) {
                    continue;
                }
                String have = directoryPath(element.getAsJsonObject());
                if (have.isEmpty()) {
                    continue;
                }
                if (path.equals(have) || path.startsWith(have + "/")) {
                    return true;
                }
            }
            return false;
        }
        for (JsonElement element : existing) {
            if (element.isJsonObject() && element.getAsJsonObject().equals(candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Re-apply reserved-directory exclusion to an existing {@code blocks.json}.
     * Later hops (armor move, 26.1 entity folders) change the texture tree after
     * the first atlas write, so this runs again on the final files.
     *
     * @return true when the file changed
     */
    public static boolean excludeReservedFromBlocks(Path packRoot, Gson gson, int to) throws IOException {
        Path blocksPath = packRoot.resolve("assets/minecraft/atlases/blocks.json".replace("/", File.separator));
        if (!Files.isRegularFile(blocksPath)) {
            return false;
        }
        JsonObject blocks = JsonUtil.readJson(gson, blocksPath);
        if (blocks == null || !blocks.has("sources") || !blocks.get("sources").isJsonArray()) {
            return false;
        }
        JsonArray sources = blocks.getAsJsonArray("sources");
        JsonArray rewritten = excludeReservedSources(packRoot, gson, to, sources);
        if (rewritten.equals(sources)) {
            return false;
        }
        blocks.add("sources", rewritten);
        JsonUtil.writeJson(gson, blocksPath, blocks);
        Logger.debug("Excluded dedicated-atlas directories from blocks.json");
        return true;
    }

    /**
     * Drop directory sources that are, or contain, a path vanilla already stitches
     * onto another atlas. Safe children of a dropped parent are added from the
     * current texture tree. Loose PNGs directly in that parent become singles.
     */
    static JsonArray excludeReservedSources(Path packRoot, Gson gson, int to, JsonArray sources) throws IOException {
        Set<String> reserved = reservedRoots(gson, to);
        if (reserved.isEmpty()) {
            return sources;
        }

        JsonArray kept = new JsonArray();
        Set<String> keptDirs = new LinkedHashSet<>();
        Set<String> droppedAncestors = new LinkedHashSet<>();
        for (JsonElement element : sources) {
            if (!element.isJsonObject()) {
                kept.add(element);
                continue;
            }
            JsonObject source = element.getAsJsonObject();
            if (!isDirectory(source)) {
                if (isSingle(source)) {
                    String path = singlePath(source);
                    if (path != null && reservedPath(path, reserved)) {
                        continue;
                    }
                }
                kept.add(source);
                continue;
            }
            String dir = directoryPath(source);
            if (dir.isEmpty()) {
                kept.add(source);
                continue;
            }
            if (reservedPath(dir, reserved)) {
                continue;
            }
            if (containsReserved(dir, reserved)) {
                droppedAncestors.add(dir);
                continue;
            }
            kept.add(source);
            keptDirs.add(dir);
        }

		// Parents that contain a reserved path (entity → entity/banner, …). Refresh
		// again when an earlier pass already removed the parent but left a loose
		// single, so files moved later (26.1 entity folders) stay covered.
		Set<String> ancestors = new LinkedHashSet<>(droppedAncestors);
		if (!keptDirs.contains("entity") && containsReserved("entity", reserved)
				&& hasLooseSingleUnder(kept, "entity")) {
			ancestors.add("entity");
		}
		for (String ancestor : ancestors) {
			for (String child : childDirectories(packRoot, ancestor)) {
				if (reservedPath(child, reserved) || containsReserved(child, reserved)) {
					continue;
				}
				if (keptDirs.add(child)) {
					kept.add(directorySource(child));
				}
			}
			for (String resource : loosePngResources(packRoot, ancestor)) {
				String path = resourcePath(resource);
				if (reservedPath(path, reserved)) {
					continue;
				}
				JsonObject single = singleSource(resource);
				if (!containsEquivalentSingle(kept, single)) {
					kept.add(single);
				}
			}
			dropMissingLooseSingles(packRoot, kept, ancestor);
		}
		return kept;
	}

    static Set<String> reservedRoots(Gson gson, int to) {
        Set<String> roots = new LinkedHashSet<>();
        if (to < Util.getVersionProtocol(gson, "1.19.3")) {
            return roots;
        }
        // Vanilla atlases from 1.19.3: banner_patterns, shield_patterns, chests, shulker_boxes.
        // banner_base.png sits next to entity/banner/, and a loose single of it
        // duplicates the sprite vanilla already puts on banner_patterns.
        roots.add("entity/banner");
        roots.add("entity/banner_base");
        roots.add("entity/shield");
        roots.add("entity/chest");
        roots.add("entity/shulker");
        if (to >= Util.getVersionProtocol(gson, "1.20")) {
            roots.add("entity/decorated_pot");
        }
        // 1.21.6 moved mob_effects onto gui with prefix mob_effect/ (collides with blocks).
        if (to >= Util.getVersionProtocol(gson, "1.21.6")) {
            roots.add("mob_effect");
        }
        // beds.json / signs.json directory-source these until 26.2 deletes both atlases.
        if (to < Util.getVersionProtocol(gson, "26.2")) {
            roots.add("entity/bed");
            roots.add("entity/signs");
        }
        return roots;
    }

    private static boolean reservedPath(String dir, Set<String> reserved) {
        for (String root : reserved) {
            if (dir.equals(root) || dir.startsWith(root + "/")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsReserved(String dir, Set<String> reserved) {
        String prefix = dir + "/";
        for (String root : reserved) {
            if (root.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static JsonObject directorySource(String dir) {
        JsonObject source = new JsonObject();
        source.addProperty("type", "directory");
        source.addProperty("source", dir);
        source.addProperty("prefix", dir + "/");
        return source;
    }

    private static JsonObject singleSource(String resource) {
        JsonObject source = new JsonObject();
        source.addProperty("type", "single");
        source.addProperty("resource", resource);
        return source;
    }

    private static boolean isDirectory(JsonObject source) {
        return "directory".equals(sourceType(source));
    }

    private static boolean isSingle(JsonObject source) {
        return "single".equals(sourceType(source));
    }

    private static String sourceType(JsonObject source) {
        if (!source.has("type") || !source.get("type").isJsonPrimitive()) {
            return "";
        }
        String type = source.get("type").getAsString();
        int colon = type.indexOf(':');
        return colon >= 0 ? type.substring(colon + 1) : type;
    }

    private static String directoryPath(JsonObject source) {
        if (!source.has("source") || !source.get("source").isJsonPrimitive()) {
            return "";
        }
        return source.get("source").getAsString().replace("\\", "/").replaceAll("^/+|/+$", "");
    }

    private static String singlePath(JsonObject source) {
        if (!source.has("resource") || !source.get("resource").isJsonPrimitive()) {
            return null;
        }
        return resourcePath(source.get("resource").getAsString());
    }

    private static String resourcePath(String resource) {
        String raw = resource.replace("\\", "/").trim();
        int colon = raw.indexOf(':');
        if (colon >= 0) {
            raw = raw.substring(colon + 1);
        }
        return raw.replaceAll("^/+", "");
    }

    private static Set<String> childDirectories(Path packRoot, String ancestor) throws IOException {
        Set<String> children = new LinkedHashSet<>();
        Path assets = packRoot.resolve("assets");
        if (!Files.isDirectory(assets)) {
            return children;
        }
        File[] namespaces = assets.toFile().listFiles();
        if (namespaces == null) {
            return children;
        }
        for (File ns : namespaces) {
            if (!ns.isDirectory()) {
                continue;
            }
            Path dir = ns.toPath().resolve("textures").resolve(ancestor.replace("/", File.separator));
            if (!Files.isDirectory(dir)) {
                continue;
            }
            File[] kids = dir.toFile().listFiles();
            if (kids == null) {
                continue;
            }
            for (File kid : kids) {
                if (kid.isDirectory()) {
                    children.add(ancestor + "/" + kid.getName());
                }
            }
        }
        return children;
    }

    private static Set<String> loosePngResources(Path packRoot, String ancestor) throws IOException {
        Set<String> resources = new LinkedHashSet<>();
        Path assets = packRoot.resolve("assets");
        if (!Files.isDirectory(assets)) {
            return resources;
        }
        File[] namespaces = assets.toFile().listFiles();
        if (namespaces == null) {
            return resources;
        }
        for (File ns : namespaces) {
            if (!ns.isDirectory()) {
                continue;
            }
            Path dir = ns.toPath().resolve("textures").resolve(ancestor.replace("/", File.separator));
            if (!Files.isDirectory(dir)) {
                continue;
            }
            File[] kids = dir.toFile().listFiles();
            if (kids == null) {
                continue;
            }
            for (File kid : kids) {
                String name = kid.getName();
                if (!kid.isFile() || !name.endsWith(".png")) {
                    continue;
                }
                String stem = name.substring(0, name.length() - 4);
                String path = ancestor + "/" + stem;
                if ("minecraft".equals(ns.getName())) {
                    resources.add(path);
                } else {
                    resources.add(ns.getName() + ":" + path);
                }
            }
        }
        return resources;
    }

    private static boolean pngExists(Path packRoot, String resource) {
        String raw = resource.replace("\\", "/").trim();
        String namespace = "minecraft";
        String path = raw;
        int colon = raw.indexOf(':');
        if (colon >= 0) {
            namespace = raw.substring(0, colon);
            path = raw.substring(colon + 1);
        }
        Path png = packRoot.resolve("assets")
                .resolve(namespace)
                .resolve("textures")
                .resolve(path.replace("/", File.separator) + ".png");
        if (Files.isRegularFile(png)) {
            return true;
        }
        if (colon >= 0) {
            return false;
        }
        Path assets = packRoot.resolve("assets");
        if (!Files.isDirectory(assets)) {
            return false;
        }
        File[] namespaces = assets.toFile().listFiles();
        if (namespaces == null) {
            return false;
        }
        for (File ns : namespaces) {
            Path other = ns.toPath().resolve("textures").resolve(path.replace("/", File.separator) + ".png");
            if (Files.isRegularFile(other)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A loose single {@code ancestor/<file>} whose PNG was moved into a subfolder
     * (26.1 entity layout) must not stay on the atlas.
     */
    private static void dropMissingLooseSingles(Path packRoot, JsonArray sources, String ancestor) {
        String prefix = ancestor + "/";
        for (int i = sources.size() - 1; i >= 0; i--) {
            JsonElement element = sources.get(i);
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject source = element.getAsJsonObject();
            if (!isSingle(source)) {
                continue;
            }
            String path = singlePath(source);
            if (path == null || !path.startsWith(prefix)) {
                continue;
            }
            String rest = path.substring(prefix.length());
            if (rest.isEmpty() || rest.indexOf('/') >= 0) {
                continue;
            }
            String resource = source.get("resource").getAsString();
            if (!pngExists(packRoot, resource)) {
                sources.remove(i);
            }
        }
    }

    private static boolean hasLooseSingleUnder(JsonArray sources, String ancestor) {
        String prefix = ancestor + "/";
        for (JsonElement element : sources) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject source = element.getAsJsonObject();
            if (!isSingle(source)) {
                continue;
            }
            String path = singlePath(source);
            if (path == null || !path.startsWith(prefix)) {
                continue;
            }
            String rest = path.substring(prefix.length());
            if (!rest.isEmpty() && rest.indexOf('/') < 0) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsEquivalentSingle(JsonArray sources, JsonObject single) {
        String resource = single.get("resource").getAsString();
        for (JsonElement element : sources) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject other = element.getAsJsonObject();
            if (isSingle(other) && other.has("resource")
                    && resource.equals(other.get("resource").getAsString())) {
                return true;
            }
        }
        return false;
    }

    private void scanTextureRoot(Path texturesPath) {
        File texturesFile = texturesPath.toFile();
        File[] children = texturesFile.listFiles();
        if (children == null) {
            return;
        }
        for (File file : children) {
            if (file.isDirectory()) {
                String name = file.getName();
                directorySources.add(name);
                findFiles(texturesPath.resolve(name), name);
            } else if (file.getName().endsWith(".png")) {
                singleSources.add(file.getName().replaceAll("\\.png$", ""));
            }
        }
    }

    private void findFiles(Path directory, String prefix) {
        File directoryFile = directory.toFile();
        if (!directoryFile.isDirectory()) {
            return;
        }
        for (File file : Objects.requireNonNull(directoryFile.listFiles())) {
            if (file.isDirectory()) {
                String nextPrefix = prefix + "/" + file.getName();
                directorySources.add(nextPrefix);
                findFiles(directory.resolve(file.getName()), nextPrefix);
            }
        }
    }
}
