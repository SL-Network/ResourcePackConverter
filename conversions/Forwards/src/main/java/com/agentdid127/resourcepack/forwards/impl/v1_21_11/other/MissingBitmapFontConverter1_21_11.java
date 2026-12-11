package com.agentdid127.resourcepack.forwards.impl.v1_21_11.other;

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
import java.util.Locale;
import java.util.Map;

/**
 * 1.21.11+ drops an entire font when any bitmap provider fails to load.
 * {@code minecraft:default} failing unloads the whole resource pack
 * ({@code Default font failed to load}).
 *
 * <p>A bitmap whose PNG is missing is retargeted when exactly one texture in
 * that namespace has the same filename ({@code sprite/kernel.png} →
 * {@code custom/kernel.png}). Zero or several matches drop the provider.
 * A missing glyph is safe; a failed provider is not.
 */
public class MissingBitmapFontConverter1_21_11 extends Converter {
	public MissingBitmapFontConverter1_21_11(PackConverter packConverter) {
		super(packConverter);
	}

	@Override
	public boolean shouldConvert(Gson gson, int from, int to) {
		// A bad bitmap provider unloads minecraft:default from 1.20 onward,
		// and the client then removes the pack. 1.21.11 is not the first version.
		return to >= Util.getVersionProtocol(gson, "1.20");
	}

	@Override
	public void convert(Pack pack) throws IOException {
		Path assets = pack.getWorkingPath().resolve("assets");
		if (!Files.isDirectory(assets)) {
			return;
		}
		Gson gson = packConverter.getGson();
		Map<String, Map<String, List<String>>> pngsByNamespace = new HashMap<>();
		int[] retargeted = {0};
		int[] dropped = {0};
		Files.walkFileTree(assets, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
				if (!isFontJson(file)) {
					return FileVisitResult.CONTINUE;
				}
				try {
					int[] counts = repairFont(gson, assets, pngsByNamespace, file);
					retargeted[0] += counts[0];
					dropped[0] += counts[1];
				} catch (IOException ignored) {
					// Best-effort per font file.
				}
				return FileVisitResult.CONTINUE;
			}
		});
		if (retargeted[0] > 0 || dropped[0] > 0) {
			Logger.log("Font bitmaps: retargeted " + retargeted[0]
				+ ", dropped " + dropped[0] + " missing provider(s)");
		}
	}

	private static boolean isFontJson(Path file) {
		if (!file.getFileName().toString().endsWith(".json")) {
			return false;
		}
		Path parent = file.getParent();
		return parent != null && parent.getFileName() != null
			&& "font".equals(parent.getFileName().toString());
	}

	/**
	 * @return {@code [retargeted, dropped]}
	 */
	static int[] repairFont(Gson gson, Path assets, Map<String, Map<String, List<String>>> pngsByNamespace,
			Path file) throws IOException {
		JsonObject root = JsonUtil.readJson(gson, file);
		if (root == null || !root.has("providers") || !root.get("providers").isJsonArray()) {
			return new int[] {0, 0};
		}
		JsonArray providers = root.getAsJsonArray("providers");
		JsonArray next = new JsonArray();
		int retargeted = 0;
		int dropped = 0;
		boolean changed = false;
		for (JsonElement element : providers) {
			if (!element.isJsonObject()) {
				next.add(element);
				continue;
			}
			JsonObject provider = element.getAsJsonObject();
			if (!isBitmap(provider) || !provider.has("file") || !provider.get("file").isJsonPrimitive()) {
				next.add(provider);
				continue;
			}
			String raw = provider.get("file").getAsString();
			ResourceLocation location = parseLocation(raw);
			if (location == null) {
				next.add(provider);
				continue;
			}
			Map<String, List<String>> pngs = pngsByNamespace.computeIfAbsent(
				location.namespace, ns -> indexPngs(assets.resolve(ns).resolve("textures")));
			String stated = texturePath(location.path);
			// minecraft:font/ascii.png and the unicode pages ship with the client.
			if ("minecraft".equals(location.namespace) && stated.startsWith("font/")) {
				next.add(provider);
				continue;
			}
			if (pngs.getOrDefault(basename(stated), Collections.<String>emptyList()).contains(stated)
				|| statedExists(assets, location.namespace, stated)) {
				next.add(provider);
				continue;
			}
			List<String> matches = pngs.getOrDefault(basename(stated), Collections.<String>emptyList());
			if (matches.size() == 1) {
				provider.addProperty("file", rewriteFile(raw, matches.get(0)));
				next.add(provider);
				retargeted++;
				changed = true;
			} else {
				dropped++;
				changed = true;
			}
		}
		if (changed) {
			root.add("providers", next);
			JsonUtil.writeJson(gson, file, root);
		}
		return new int[] {retargeted, dropped};
	}

	private static boolean statedExists(Path assets, String namespace, String texturePath) {
		Path textures = assets.resolve(namespace).resolve("textures");
		Path file = textures.resolve(texturePath.replace("/", textures.getFileSystem().getSeparator())).normalize();
		return file.startsWith(textures.normalize()) && Files.isRegularFile(file);
	}

	private static boolean isBitmap(JsonObject provider) {
		if (!provider.has("type") || !provider.get("type").isJsonPrimitive()) {
			return false;
		}
		String type = provider.get("type").getAsString();
		int colon = type.indexOf(':');
		String name = colon >= 0 ? type.substring(colon + 1) : type;
		return "bitmap".equals(name);
	}

	static ResourceLocation parseLocation(String raw) {
		if (raw == null) {
			return null;
		}
		String trimmed = raw.replace("\\", "/").trim();
		if (trimmed.isEmpty() || trimmed.startsWith("#")) {
			return null;
		}
		String namespace = "minecraft";
		String path = trimmed;
		int colon = trimmed.indexOf(':');
		if (colon >= 0) {
			namespace = trimmed.substring(0, colon);
			path = trimmed.substring(colon + 1);
		}
		path = path.replaceAll("^/+", "");
		if (namespace.isEmpty() || path.isEmpty() || path.contains(":")
			|| path.contains("..") || namespace.contains("/")) {
			return null;
		}
		return new ResourceLocation(namespace, path);
	}

	private static String texturePath(String path) {
		String normalized = path.replace("\\", "/");
		if (normalized.toLowerCase(Locale.ROOT).endsWith(".png")) {
			return normalized;
		}
		return normalized + ".png";
	}

	private static String basename(String texturePath) {
		int slash = texturePath.lastIndexOf('/');
		return slash >= 0 ? texturePath.substring(slash + 1) : texturePath;
	}

	static String rewriteFile(String original, String texturePath) {
		int colon = original.indexOf(':');
		if (colon >= 0) {
			return original.substring(0, colon) + ":" + texturePath;
		}
		return texturePath;
	}

	private static Map<String, List<String>> indexPngs(Path textures) {
		Map<String, List<String>> byName = new HashMap<>();
		if (!Files.isDirectory(textures)) {
			return byName;
		}
		try {
			Files.walkFileTree(textures, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
					String name = file.getFileName().toString();
					if (!name.toLowerCase(Locale.ROOT).endsWith(".png")) {
						return FileVisitResult.CONTINUE;
					}
					String rel = textures.relativize(file).toString().replace('\\', '/');
					byName.computeIfAbsent(name, key -> new ArrayList<>()).add(rel);
					return FileVisitResult.CONTINUE;
				}
			});
		} catch (IOException ignored) {
			// Incomplete index: missing files are dropped rather than left broken.
		}
		return byName;
	}

	static final class ResourceLocation {
		final String namespace;
		final String path;

		ResourceLocation(String namespace, String path) {
			this.namespace = namespace;
			this.path = path;
		}
	}
}
