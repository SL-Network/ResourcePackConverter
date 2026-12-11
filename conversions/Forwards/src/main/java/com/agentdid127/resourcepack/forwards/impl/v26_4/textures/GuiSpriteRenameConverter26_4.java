package com.agentdid127.resourcepack.forwards.impl.v26_4.textures;

import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.FileUtil;
import com.agentdid127.resourcepack.library.utilities.JsonUtil;
import com.agentdid127.resourcepack.library.utilities.Logger;
import com.agentdid127.resourcepack.library.utilities.ReviewFindings;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 26.4 (pack_format 104.0): GUI sprite renames and removals.
 *
 * <p>Evidence: {@code knowledge/renames/26.3-26.4.json} removed_sample + same-hash
 * moves; minecraft.net / wiki Java Edition 26.4 resource pack notes.
 */
public class GuiSpriteRenameConverter26_4 extends Converter {
	/** Relative to {@code textures/gui/sprites/}. */
	private static final String[][] MOVES = {
		{"friends/button.png", "friends/tab.png"},
		{"friends/button_highlighted.png", "friends/tab_highlighted.png"},
		{"friends/loading.png", "widget/loading.png"},
		{"pause_menu/social_interactions.png", "pause_menu/feedback.png"},
	};

	/** Relative to {@code textures/gui/sprites/}. Deleted (no replacement). */
	private static final String[] REMOVED = {
		"friends/button_disabled.png",
		"friends/remove.png",
		"pause_menu/player_reporting.png",
		"toast/social_interactions.png",
	};

	public GuiSpriteRenameConverter26_4(PackConverter packConverter) {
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

		List<String> removed = new ArrayList<>();
		List<String> langBlocked = new ArrayList<>();
		List<String> particleRemoved = new ArrayList<>();

		File[] namespaces = assets.toFile().listFiles();
		if (namespaces == null) {
			return;
		}
		for (File nsDir : namespaces) {
			if (!nsDir.isDirectory()) {
				continue;
			}
			Path sprites = nsDir.toPath().resolve("textures/gui/sprites".replace("/", File.separator));
			if (Files.isDirectory(sprites)) {
				for (String[] move : MOVES) {
					moveSprite(sprites, move[0], move[1]);
				}
				for (String rem : REMOVED) {
					if (deleteSprite(sprites, rem)) {
						removed.add(nsDir.getName() + ":" + rem);
					}
				}
			}

			Path particles = nsDir.toPath().resolve("particles");
			if (Files.isDirectory(particles)) {
				Path snowball = particles.resolve("item_snowball.json");
				if (Files.isRegularFile(snowball)) {
					Files.delete(snowball);
					particleRemoved.add(nsDir.getName() + ":particles/item_snowball.json");
					Logger.debug("Deleted particles/item_snowball.json");
				}
			}

			Path langDir = nsDir.toPath().resolve("lang");
			if (Files.isDirectory(langDir)) {
				scanLangBlocked(langDir, packConverter.getGson(), langBlocked, nsDir.getName());
			}
		}

		List<JsonObject> findings = new ArrayList<>();
		if (!removed.isEmpty()) {
			findings.add(ReviewFindings.finding(
				"gui_sprite_removed_26_4",
				"26.4 removed GUI sprites with no replacement; deleted pack overrides",
				removed));
		}
		if (!particleRemoved.isEmpty()) {
			findings.add(ReviewFindings.finding(
				"particle_item_snowball_removed_26_4",
				"26.4 removed particle item_snowball; deleted pack definition",
				particleRemoved));
		}
		if (!langBlocked.isEmpty()) {
			findings.add(ReviewFindings.finding(
				"lang_keys_blocked_26_4",
				"26.4 ignores resource-pack overrides for menu.custom_options* / menu.custom_screen_info*",
				langBlocked));
		}
		ReviewFindings.append(pack.getWorkingPath(), packConverter.getGson(), findings);
	}

	private static void moveSprite(Path sprites, String fromRel, String toRel) throws IOException {
		Path from = sprites.resolve(fromRel.replace("/", File.separator));
		Path to = sprites.resolve(toRel.replace("/", File.separator));
		if (!Files.exists(from)) {
			return;
		}
		FileUtil.ensureParentExists(to);
		if (Files.exists(to)) {
			Files.delete(from);
		} else {
			Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
			Logger.debug("Moved GUI sprite " + fromRel + " → " + toRel);
		}
		Path fromMeta = from.resolveSibling(from.getFileName().toString() + ".mcmeta");
		Path toMeta = to.resolveSibling(to.getFileName().toString() + ".mcmeta");
		if (Files.exists(fromMeta)) {
			FileUtil.ensureParentExists(toMeta);
			if (Files.exists(toMeta)) {
				Files.delete(fromMeta);
			} else {
				Files.move(fromMeta, toMeta, StandardCopyOption.REPLACE_EXISTING);
			}
		}
	}

	private static boolean deleteSprite(Path sprites, String rel) throws IOException {
		Path file = sprites.resolve(rel.replace("/", File.separator));
		boolean deleted = false;
		if (Files.exists(file)) {
			Files.delete(file);
			deleted = true;
			Logger.debug("Deleted removed GUI sprite " + rel);
		}
		Path meta = file.resolveSibling(file.getFileName().toString() + ".mcmeta");
		if (Files.exists(meta)) {
			Files.delete(meta);
			deleted = true;
		}
		return deleted;
	}

	private static void scanLangBlocked(Path langDir, Gson gson, List<String> blocked, String ns)
		throws IOException {
		try (DirectoryStream<Path> stream = Files.newDirectoryStream(langDir, "*.json")) {
			for (Path lang : stream) {
				JsonObject obj = JsonUtil.readJson(gson, lang);
				if (obj == null) {
					continue;
				}
				for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
					String key = e.getKey();
					if (key.startsWith("menu.custom_options") || key.startsWith("menu.custom_screen_info")) {
						blocked.add(ns + "/lang/" + lang.getFileName() + ":" + key);
					}
				}
			}
		}
	}
}
