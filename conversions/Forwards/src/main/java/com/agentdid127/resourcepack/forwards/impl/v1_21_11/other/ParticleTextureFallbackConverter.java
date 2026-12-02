package com.agentdid127.resourcepack.forwards.impl.v1_21_11.other;

import com.agentdid127.resourcepack.forwards.impl.v26_2.other.BedsSignsConverter26_2;
import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.JsonUtil;
import com.agentdid127.resourcepack.library.utilities.Logger;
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
import java.util.List;
import java.util.Map;

/**
 * Modern clients warn when a model has {@code textures} but no {@code particle} slot
 * ({@code Missing texture references in model … particle}). Adventure packs often omit it.
 *
 * <p>When {@code textures} is non-empty and {@code particle} is absent, set
 * {@code "particle": "#&lt;key&gt;"} referencing an existing texture key ({@code layer0},
 * {@code 0}, or the first key). Does not invent texture paths.
 */
public class ParticleTextureFallbackConverter extends Converter {
	private static final int MAX_REVIEWS = 40;
	private final int to;

	public ParticleTextureFallbackConverter(PackConverter packConverter, int to) {
		super(packConverter);
		this.to = to;
	}

	@Override
	public boolean shouldConvert(Gson gson, int from, int to) {
		return to >= Util.getVersionProtocol(gson, "1.21.11");
	}

	@Override
	public void convert(Pack pack) throws IOException {
		Path assets = pack.getWorkingPath().resolve("assets");
		if (!Files.isDirectory(assets)) {
			return;
		}
		Gson gson = packConverter.getGson();
		File[] namespaces = assets.toFile().listFiles();
		if (namespaces == null) {
			return;
		}
		int[] filled = {0};
		List<JsonObject> reviews = new ArrayList<>();
		Path vanilla = locateVanillaTextures(pack);
		for (File nsDir : namespaces) {
			if (!nsDir.isDirectory()) {
				continue;
			}
			Path modelsRoot = nsDir.toPath().resolve("models");
			if (!Files.isDirectory(modelsRoot)) {
				continue;
			}
			Files.walkFileTree(modelsRoot, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
					if (!file.getFileName().toString().endsWith(".json")) {
						return FileVisitResult.CONTINUE;
					}
					try {
						if (repairParticle(gson, file)) {
							filled[0]++;
						}
						if (reviews.size() < MAX_REVIEWS) {
							reviewMissingFaceTextures(gson, pack.getWorkingPath(), vanilla, file, reviews);
						}
					} catch (IOException ignored) {
						// best-effort
					}
					return FileVisitResult.CONTINUE;
				}
			});
		}
		if (filled[0] > 0) {
			Logger.log("Filled missing particle texture slot on " + filled[0] + " model(s)");
		}
		if (!reviews.isEmpty()) {
			BedsSignsConverter26_2.appendReviewFindings(pack.getWorkingPath(), gson, reviews);
			Logger.log("Review: missing_model_texture on " + reviews.size() + " model texture(s)");
		}
	}

	/**
	 * @return true if the model was written with a new particle ref
	 */
	static boolean repairParticle(Gson gson, Path file) throws IOException {
		JsonObject model = JsonUtil.readJson(gson, file);
		if (model == null || !model.has("textures") || !model.get("textures").isJsonObject()) {
			return false;
		}
		JsonObject textures = model.getAsJsonObject("textures");
		if (textures.size() == 0) {
			return false;
		}
		if (!textures.has("particle")) {
			String key = pickParticleSourceKey(textures);
			if (key == null) {
				return false;
			}
			textures.addProperty("particle", "#" + key);
			JsonUtil.writeJson(gson, file, model);
			return true;
		}
		if (!textures.get("particle").isJsonPrimitive()) {
			return false;
		}
		String particle = textures.get("particle").getAsString().trim();
		if (particle.isEmpty() || particle.startsWith("#") || textureExists(file, particle)) {
			return false;
		}
		String key = pickKeyWithExistingPng(file, textures);
		if (key == null) {
			return false;
		}
		textures.addProperty("particle", "#" + key);
		JsonUtil.writeJson(gson, file, model);
		return true;
	}

	/**
	 * Face (and leftover particle) paths whose PNG is neither in the pack nor vanilla.
	 * Does not invent a file. Skips {@code #} references.
	 */
	private void reviewMissingFaceTextures(
		Gson gson,
		Path packRoot,
		Path vanillaTextures,
		Path file,
		List<JsonObject> reviews
	) throws IOException {
		if (reviews.size() >= MAX_REVIEWS) {
			return;
		}
		JsonObject model = JsonUtil.readJson(gson, file);
		if (model == null || !model.has("textures") || !model.get("textures").isJsonObject()) {
			return;
		}
		JsonObject textures = model.getAsJsonObject("textures");
		List<String> missing = new ArrayList<>();
		for (Map.Entry<String, JsonElement> entry : textures.entrySet()) {
			if (!entry.getValue().isJsonPrimitive()) {
				continue;
			}
			String raw = entry.getValue().getAsString().trim();
			if (raw.isEmpty() || raw.startsWith("#")) {
				continue;
			}
			if (textureExists(file, raw) || vanillaTextureExists(vanillaTextures, raw)) {
				continue;
			}
			if (!missing.contains(raw)) {
				missing.add(raw);
			}
		}
		if (missing.isEmpty()) {
			return;
		}
		String rel = packRoot.relativize(file).toString().replace("\\", "/");
		JsonObject finding = new JsonObject();
		finding.addProperty("level", "review");
		finding.addProperty("id", "missing_model_texture");
		finding.addProperty("path", rel);
		finding.addProperty("msg", rel + " references missing texture(s) " + String.join(", ", missing)
			+ "; not invented");
		reviews.add(finding);
	}

	/**
	 * Prefer {@code layer0}, then {@code 0}, else first key whose value is not {@code #particle}.
	 */
	static String pickParticleSourceKey(JsonObject textures) {
		if (textures.has("layer0") && isUsableParticleSource(textures, "layer0")) {
			return "layer0";
		}
		if (textures.has("0") && isUsableParticleSource(textures, "0")) {
			return "0";
		}
		for (Map.Entry<String, JsonElement> entry : textures.entrySet()) {
			if (isUsableParticleSource(textures, entry.getKey())) {
				return entry.getKey();
			}
		}
		return null;
	}

	private static boolean isUsableParticleSource(JsonObject textures, String key) {
		JsonElement value = textures.get(key);
		if (value == null || !value.isJsonPrimitive()) {
			return false;
		}
		String raw = value.getAsString().trim();
		// Avoid "#particle" → "#particle" cycles.
		return !raw.equals("#particle");
	}

	/** Another key whose value is a PNG that exists in the pack. */
	private static String pickKeyWithExistingPng(Path modelFile, JsonObject textures) {
		String[] preferred = {"layer0", "0"};
		for (String key : preferred) {
			if ("particle".equals(key) || !textures.has(key) || !textures.get(key).isJsonPrimitive()) {
				continue;
			}
			String raw = textures.get(key).getAsString().trim();
			if (!raw.isEmpty() && !raw.startsWith("#") && textureExists(modelFile, raw)) {
				return key;
			}
		}
		for (Map.Entry<String, JsonElement> entry : textures.entrySet()) {
			if ("particle".equals(entry.getKey()) || !entry.getValue().isJsonPrimitive()) {
				continue;
			}
			String raw = entry.getValue().getAsString().trim();
			if (!raw.isEmpty() && !raw.startsWith("#") && textureExists(modelFile, raw)) {
				return entry.getKey();
			}
		}
		return null;
	}

	static boolean textureExists(Path modelFile, String raw) {
		String namespace = "minecraft";
		String path = raw.replace("\\", "/").trim();
		int colon = path.indexOf(':');
		if (colon >= 0) {
			namespace = path.substring(0, colon);
			path = path.substring(colon + 1);
		}
		if (path.isEmpty() || path.contains("..")) {
			return false;
		}
		Path assets = assetsRoot(modelFile);
		if (assets == null) {
			return false;
		}
		Path png = assets.resolve(namespace).resolve("textures").resolve(path + ".png");
		return Files.isRegularFile(png);
	}

	private static Path assetsRoot(Path modelFile) {
		Path cur = modelFile.getParent();
		while (cur != null) {
			Path name = cur.getFileName();
			if (name != null && "assets".equals(name.toString())) {
				return cur;
			}
			cur = cur.getParent();
		}
		return null;
	}

	private Path locateVanillaTextures(Pack pack) {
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
		if (pack.getWorkingPath() != null) {
			Path abs = pack.getWorkingPath().toAbsolutePath().normalize();
			for (Path parent = abs; parent != null; parent = parent.getParent()) {
				roots.add(parent.resolve("knowledge").resolve("vanilla"));
			}
		}
		Gson gson = packConverter.getGson();
		Path best = null;
		int bestProtocol = -1;
		for (Path root : roots) {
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
				int protocol = Util.getVersionProtocol(gson, child.getName());
				if (protocol <= 0 || protocol > to || protocol <= bestProtocol) {
					continue;
				}
				bestProtocol = protocol;
				best = child.toPath();
			}
		}
		if (best == null) {
			return null;
		}
		return best.resolve("assets/minecraft/textures".replace("/", File.separator));
	}

	private static boolean vanillaTextureExists(Path vanillaTextures, String raw) {
		if (vanillaTextures == null) {
			// No tree to check. Assume minecraft paths exist so we do not review every vanilla ref.
			String path = raw.replace("\\", "/").trim();
			return path.indexOf(':') < 0 || path.startsWith("minecraft:");
		}
		String path = raw.replace("\\", "/").trim();
		int colon = path.indexOf(':');
		if (colon >= 0) {
			String namespace = path.substring(0, colon);
			if (!"minecraft".equals(namespace)) {
				return false;
			}
			path = path.substring(colon + 1);
		}
		if (path.isEmpty() || path.contains("..")) {
			return false;
		}
		return Files.isRegularFile(vanillaTextures.resolve(path + ".png"));
	}
}
