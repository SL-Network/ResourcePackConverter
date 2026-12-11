package com.agentdid127.resourcepack.forwards.impl.v26_4.other;

import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.FileUtil;
import com.agentdid127.resourcepack.library.utilities.Logger;
import com.agentdid127.resourcepack.library.utilities.ReviewFindings;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 26.4 (pack_format 104.0): {@code screenquad.vsh} → {@code screentriangle.vsh};
 * {@code blit_depth.fsh} removed.
 *
 * <p>Evidence: {@code knowledge/renames/26.3-26.4.json} removed_sample;
 * minecraft.net 26.4 shader notes. Packs converted from ≤1.21.11 already had
 * core shaders stripped by {@code IncompatibleCoreShaderStripper26_1}; this hop
 * matters for 26.1–26.3 packs that still ship core overrides.
 */
public class ShaderScreenTriangleConverter26_4 extends Converter {
	public ShaderScreenTriangleConverter26_4(PackConverter packConverter) {
		super(packConverter);
	}

	@Override
	public boolean shouldConvert(Gson gson, int from, int to) {
		return from < Util.getVersionProtocol(gson, "26.4")
			&& to >= Util.getVersionProtocol(gson, "26.4");
	}

	@Override
	public void convert(Pack pack) throws IOException {
		Path core = pack.getWorkingPath()
			.resolve("assets/minecraft/shaders/core".replace("/", File.separator));
		if (!Files.isDirectory(core)) {
			return;
		}

		List<String> blitRemoved = new ArrayList<>();
		renameStem(core, "screenquad", "screentriangle");

		for (String ext : new String[]{".fsh", ".vsh", ".json"}) {
			Path blit = core.resolve("blit_depth" + ext);
			if (Files.exists(blit)) {
				Files.delete(blit);
				blitRemoved.add("shaders/core/blit_depth" + ext);
				Logger.debug("Deleted shaders/core/blit_depth" + ext);
			}
		}

		if (!blitRemoved.isEmpty()) {
			List<JsonObject> findings = new ArrayList<>();
			findings.add(ReviewFindings.finding(
				"shader_blit_depth_removed_26_4",
				"26.4 removed core/blit_depth; deleted pack override",
				blitRemoved));
			ReviewFindings.append(pack.getWorkingPath(), packConverter.getGson(), findings);
		}
	}

	private static void renameStem(Path core, String fromStem, String toStem) throws IOException {
		for (String ext : new String[]{".vsh", ".fsh", ".json"}) {
			Path from = core.resolve(fromStem + ext);
			if (!Files.exists(from)) {
				continue;
			}
			Path to = core.resolve(toStem + ext);
			FileUtil.ensureParentExists(to);
			if (Files.exists(to)) {
				Files.delete(from);
			} else {
				Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
				Logger.debug("Renamed shader " + fromStem + ext + " → " + toStem + ext);
			}
		}
	}
}
