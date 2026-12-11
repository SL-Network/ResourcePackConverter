package com.agentdid127.resourcepack.forwards.impl.v26_4.other;

import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.JsonUtil;
import com.agentdid127.resourcepack.library.utilities.Logger;
import com.agentdid127.resourcepack.library.utilities.ReviewFindings;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;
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
import java.util.Locale;

/**
 * 26.4 (pack_format 104.0): {@code block/cube_top} parent removed.
 *
 * <p>Evidence: {@code knowledge/renames/26.3-26.4.json} removed_sample lists
 * {@code models/block/cube_top.json}; vanilla {@code cube_bottom_top} remains.
 */
public class CubeTopParentConverter26_4 extends Converter {
	private static final String NEW_PARENT = "minecraft:block/cube_bottom_top";

	public CubeTopParentConverter26_4(PackConverter packConverter) {
		super(packConverter);
	}

	@Override
	public boolean shouldConvert(Gson gson, int from, int to) {
		return from < Util.getVersionProtocol(gson, "26.4")
			&& to >= Util.getVersionProtocol(gson, "26.4");
	}

	@Override
	public void convert(Pack pack) throws IOException {
		Path assets = pack.getWorkingPath().resolve("assets");
		if (!Files.isDirectory(assets)) {
			return;
		}

		final Gson gson = packConverter.getGson();
		final List<String> rewritten = new ArrayList<>();

		File[] namespaces = assets.toFile().listFiles();
		if (namespaces == null) {
			return;
		}
		for (File nsDir : namespaces) {
			if (!nsDir.isDirectory()) {
				continue;
			}
			Path models = nsDir.toPath().resolve("models");
			if (!Files.isDirectory(models)) {
				continue;
			}
			Files.walkFileTree(models, new SimpleFileVisitor<Path>() {
				@Override
				public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
					if (!file.getFileName().toString().endsWith(".json")) {
						return FileVisitResult.CONTINUE;
					}
					try {
						if (rewriteModel(gson, file)) {
							String rel = pack.getWorkingPath().relativize(file).toString().replace('\\', '/');
							rewritten.add(rel);
							Logger.debug("Rewrote cube_top parent in " + file.getFileName());
						}
					} catch (IOException ignored) {
						// Best-effort per model.
					}
					return FileVisitResult.CONTINUE;
				}
			});
		}

		if (!rewritten.isEmpty()) {
			List<JsonObject> findings = new ArrayList<>();
			findings.add(ReviewFindings.finding(
				"cube_top_parent_rewritten_26_4",
				"26.4 removed block/cube_top; rewrote parent to cube_bottom_top",
				rewritten));
			ReviewFindings.append(pack.getWorkingPath(), gson, findings);
		}
	}

	static boolean rewriteModel(Gson gson, Path file) throws IOException {
		JsonObject model = JsonUtil.readJson(gson, file);
		if (model == null || !model.has("parent") || !model.get("parent").isJsonPrimitive()) {
			return false;
		}
		String parent = model.get("parent").getAsString().replace('\\', '/').trim();
		String normalized = parent.toLowerCase(Locale.ROOT);
		if (normalized.startsWith("minecraft:")) {
			normalized = normalized.substring("minecraft:".length());
		}
		if (!normalized.equals("block/cube_top")) {
			return false;
		}

		model.addProperty("parent", NEW_PARENT);

		if (model.has("textures") && model.get("textures").isJsonObject()) {
			JsonObject textures = model.getAsJsonObject("textures");
			String top = null;
			if (textures.has("top") && textures.get("top").isJsonPrimitive()) {
				top = textures.get("top").getAsString();
			} else if (textures.has("up") && textures.get("up").isJsonPrimitive()) {
				top = textures.get("up").getAsString();
			}
			if (top != null) {
				if (!textures.has("bottom")) {
					textures.addProperty("bottom", top);
				}
				if (!textures.has("side")) {
					textures.addProperty("side", top);
				}
				if (!textures.has("top")) {
					textures.addProperty("top", top);
				}
			}
		}

		JsonUtil.writeJson(gson, file, model);
		return true;
	}
}
