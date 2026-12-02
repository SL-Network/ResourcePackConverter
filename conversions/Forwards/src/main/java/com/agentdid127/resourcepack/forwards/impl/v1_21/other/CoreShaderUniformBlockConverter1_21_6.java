package com.agentdid127.resourcepack.forwards.impl.v1_21.other;

import com.agentdid127.resourcepack.forwards.impl.v26_2.other.BedsSignsConverter26_2;
import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.Logger;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.21.6 (pack_format 63): core-shader uniforms moved into std140 blocks.
 *
 * <p>Leaving a 1.21.5 core override in place makes 1.21.6+ reject the whole pack.
 * Client evidence (rocking_chair, 1.21.11):
 * <ul>
 *   <li>{@code core/position} — {@code fog_distance} undefined; {@code FogColor} conflicts
 *       with the {@code Fog} block from {@code fog.glsl}</li>
 *   <li>{@code core/position_color} linked with vanilla {@code debug_point.vsh} —
 *       {@code ColorModulator} is in {@code DynamicTransforms} and also a loose uniform</li>
 * </ul>
 * The game then logs {@code removing all selected resourcepacks}. 26.x avoids this only
 * because {@code IncompatibleCoreShaderStripper26_1} deletes the overrides; this hop
 * keeps them and rewrites the mechanical ABI change.
 *
 * <p>Jar diff (client {@code assets/minecraft/shaders}):
 * <ul>
 *   <li>1.21.5 → 1.21.6: loose {@code ModelViewMat}, {@code ProjMat}, {@code ColorModulator},
 *       {@code FogStart}/{@code FogEnd}/{@code FogColor}/{@code FogShape}, {@code ScreenSize}
 *       move into {@code dynamictransforms.glsl}, {@code projection.glsl}, {@code fog.glsl},
 *       {@code globals.glsl}. {@code fog_distance} + {@code vertexDistance} + {@code linear_fog}
 *       become {@code fog_spherical_distance} / {@code fog_cylindrical_distance} and
 *       {@code apply_fog}.</li>
 *   <li>1.21.9: core shaders {@code #version 150} → {@code #version 330} (1.21.8 is still 150).</li>
 *   <li>1.21.11: {@code LineWidth} leaves {@code DynamicTransforms} and becomes
 *       {@code in float LineWidth} (1.21.10 still has it in the block).</li>
 * </ul>
 *
 * <p>Block bodies are not copied into the pack. {@code #moj_import} pulls the target
 * client's include, so the std140 layout matches that version. Packs that override
 * {@code fog.glsl} with the pre-1.21.6 {@code fog_distance} API drop that override;
 * otherwise every import would keep the old functions.
 */
public class CoreShaderUniformBlockConverter1_21_6 extends Converter {
	private static final Pattern LOOSE_UNIFORM = Pattern.compile(
		"(?m)^[ \\t]*uniform[ \\t]+(?:mat4|vec4|vec3|vec2|float|int)[ \\t]+"
			+ "(ModelViewMat|ProjMat|ColorModulator|ModelOffset|TextureMat|LineWidth|"
			+ "FogStart|FogEnd|FogColor|FogShape|ScreenSize|GlintAlpha|GameTime|MenuBlurRadius)"
			+ "[ \\t]*;[ \\t]*(?://.*)?\\r?\\n?");

	private static final Pattern FOG_DISTANCE_ASSIGN = Pattern.compile(
		"(?m)^([ \\t]*)vertexDistance[ \\t]*=[ \\t]*fog_distance\\([ \\t]*([^,\\n]+?)[ \\t]*,[ \\t]*FogShape[ \\t]*\\)[ \\t]*;[ \\t]*\\r?\\n?");

	private static final Pattern FOG_DISTANCE_CALL = Pattern.compile(
		"fog_distance\\([ \\t]*([^,\\n]+?)[ \\t]*,[ \\t]*FogShape[ \\t]*\\)");

	private static final Pattern LINEAR_FOG_VERTEX = Pattern.compile(
		"linear_fog\\(\\s*(.+?)\\s*,\\s*vertexDistance\\s*,\\s*FogStart\\s*,\\s*FogEnd\\s*,\\s*FogColor\\s*\\)");

	private static final Pattern LINEAR_FOG_ANY = Pattern.compile(
		"linear_fog\\(\\s*(.+?)\\s*,\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*,\\s*FogStart\\s*,\\s*FogEnd\\s*,\\s*FogColor\\s*\\)");

	private static final Pattern LINEAR_FOG_FADE_VERTEX = Pattern.compile(
		"linear_fog_fade\\(\\s*vertexDistance\\s*,\\s*FogStart\\s*,\\s*FogEnd\\s*\\)");

	private static final Pattern LINEAR_FOG_FADE_ANY = Pattern.compile(
		"linear_fog_fade\\(\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*,\\s*FogStart\\s*,\\s*FogEnd\\s*\\)");

	private static final Pattern VERTEX_DISTANCE_DECL = Pattern.compile(
		"(?m)^([ \\t]*)(in|out)[ \\t]+float[ \\t]+vertexDistance[ \\t]*;");

	private static final Pattern VERSION_150 = Pattern.compile("(?m)^#version[ \\t]+150\\b");

	private static final Pattern VERSION_LINE = Pattern.compile("(?m)^#version[ \\t]+\\d+.*\\R");

	private static final String APPLY_FOG_TAIL =
		", FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd, FogColor)";

	private boolean bumpGlsl330;
	private boolean lineWidthAttribute;

	public CoreShaderUniformBlockConverter1_21_6(PackConverter packConverter) {
		super(packConverter);
	}

	@Override
	public boolean shouldConvert(Gson gson, int from, int to) {
		int v16 = Util.getVersionProtocol(gson, "1.21.6");
		int v19 = Util.getVersionProtocol(gson, "1.21.9");
		int v111 = Util.getVersionProtocol(gson, "1.21.11");
		this.bumpGlsl330 = to >= v19;
		this.lineWidthAttribute = to >= v111;
		// 1.21.11 → 26.x is the stripper's job. Earlier sources still need this ABI.
		return from < v111 && to >= v16;
	}

	@Override
	public void convert(Pack pack) throws IOException {
		Path assets = pack.getWorkingPath().resolve("assets");
		if (!Files.isDirectory(assets)) {
			return;
		}

		List<String> rewritten = new ArrayList<>();
		List<String> removedFogIncludes = new ArrayList<>();
		List<String> reviews = new ArrayList<>();

		Files.walkFileTree(assets, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
				String name = file.getFileName().toString();
				if (!(name.endsWith(".vsh") || name.endsWith(".fsh") || name.endsWith(".glsl"))) {
					return FileVisitResult.CONTINUE;
				}
				String rel = pack.getWorkingPath().relativize(file).toString().replace('\\', '/');
				if (!rel.contains("/shaders/")) {
					return FileVisitResult.CONTINUE;
				}
				String src = Files.readString(file, StandardCharsets.UTF_8);
				if (name.equals("fog.glsl") && isLegacyFogInclude(src)) {
					Files.deleteIfExists(file);
					removedFogIncludes.add(rel);
					Logger.log("Removed pre-1.21.6 fog.glsl override " + rel
						+ " (fog_distance API); vanilla fog.glsl is used instead");
					return FileVisitResult.CONTINUE;
				}
				String next = rewrite(src, name.endsWith(".vsh"));
				if (!next.equals(src)) {
					Files.writeString(file, next, StandardCharsets.UTF_8);
					rewritten.add(rel);
					Logger.log("Rewrote core shader uniforms for 1.21.6+ in " + rel);
					if (next.contains("FogShape") || next.contains("fog_distance(")) {
						reviews.add(rel);
					}
				}
				return FileVisitResult.CONTINUE;
			}
		});

		List<JsonObject> findings = new ArrayList<>();
		if (!rewritten.isEmpty()) {
			JsonObject f = new JsonObject();
			f.addProperty("level", "info");
			f.addProperty("id", "shader_uniform_blocks_1_21_6");
			f.addProperty("msg", "Moved loose core-shader uniforms into 1.21.6+ blocks ("
				+ rewritten.size() + " file(s)); #version 330 from 1.21.9; LineWidth vertex input from 1.21.11");
			findings.add(f);
		}
		for (String path : removedFogIncludes) {
			JsonObject f = new JsonObject();
			f.addProperty("level", "warn");
			f.addProperty("id", "shader_legacy_fog_include_removed_1_21_6");
			f.addProperty("msg", "Removed pack fog.glsl that still defines fog_distance; "
				+ "1.21.6+ fog lives in a uniform block and moj_import must resolve vanilla");
			f.addProperty("path", path);
			findings.add(f);
		}
		for (String path : reviews) {
			JsonObject f = new JsonObject();
			f.addProperty("level", "review");
			f.addProperty("id", "shader_fog_shape_review_1_21_6");
			f.addProperty("msg", "FogShape / fog_distance remains after the 1.21.6 fog split; "
				+ "the client no longer selects a single fog shape");
			f.addProperty("path", path);
			findings.add(f);
		}
		BedsSignsConverter26_2.appendReviewFindings(pack.getWorkingPath(), packConverter.getGson(), findings);
	}

	private static boolean isLegacyFogInclude(String src) {
		return src.contains("float fog_distance") || src.contains("vec4 linear_fog(");
	}

	private String rewrite(String src, boolean vertexShader) {
		String next = src;
		next = FOG_DISTANCE_ASSIGN.matcher(next).replaceAll(
			"$1sphericalVertexDistance = fog_spherical_distance($2);\n"
				+ "$1cylindricalVertexDistance = fog_cylindrical_distance($2);\n");
		next = LINEAR_FOG_VERTEX.matcher(next).replaceAll(
			"apply_fog($1, sphericalVertexDistance, cylindricalVertexDistance" + APPLY_FOG_TAIL);
		next = LINEAR_FOG_FADE_VERTEX.matcher(next).replaceAll(
			"(1.0 - total_fog_value(sphericalVertexDistance, cylindricalVertexDistance, "
				+ "FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart, FogRenderDistanceEnd))");
		next = VERTEX_DISTANCE_DECL.matcher(next).replaceAll(
			"$1$2 float sphericalVertexDistance;\n$1$2 float cylindricalVertexDistance;");
		next = next.replaceAll("\\bvertexDistance\\b", "sphericalVertexDistance");
		next = FOG_DISTANCE_CALL.matcher(next).replaceAll("fog_spherical_distance($1)");
		next = LINEAR_FOG_ANY.matcher(next).replaceAll(
			"apply_fog($1, $2, $2" + APPLY_FOG_TAIL);
		next = LINEAR_FOG_FADE_ANY.matcher(next).replaceAll(
			"(1.0 - total_fog_value($1, $1, FogEnvironmentalStart, FogEnvironmentalEnd, "
				+ "FogRenderDistanceStart, FogRenderDistanceEnd))");

		if (lineWidthAttribute && vertexShader) {
			next = next.replaceAll(
				"(?m)^([ \\t]*)uniform[ \\t]+float[ \\t]+LineWidth[ \\t]*;[ \\t]*(?://.*)?\\r?\\n?",
				"$1in float LineWidth;\n");
		}

		next = LOOSE_UNIFORM.matcher(next).replaceAll("");
		next = ensureImports(next);
		if (bumpGlsl330) {
			next = VERSION_150.matcher(next).replaceAll("#version 330");
		}
		return next;
	}

	private String ensureImports(String src) {
		List<String> imports = new ArrayList<>();
		if (needsFog(src) && !hasImport(src, "fog.glsl")) {
			imports.add("#moj_import <minecraft:fog.glsl>");
		}
		if (needsGlobals(src) && !hasImport(src, "globals.glsl")) {
			imports.add("#moj_import <minecraft:globals.glsl>");
		}
		if (needsDynamic(src) && !hasImport(src, "dynamictransforms.glsl")) {
			imports.add("#moj_import <minecraft:dynamictransforms.glsl>");
		}
		if (uses(src, "ProjMat") && !hasImport(src, "projection.glsl")) {
			imports.add("#moj_import <minecraft:projection.glsl>");
		}
		if (imports.isEmpty()) {
			return src;
		}
		String block = String.join("\n", imports) + "\n";
		Matcher version = VERSION_LINE.matcher(src);
		if (version.find()) {
			return src.substring(0, version.end()) + block + src.substring(version.end());
		}
		return block + src;
	}

	private boolean needsFog(String src) {
		return uses(src, "fog_spherical_distance")
			|| uses(src, "fog_cylindrical_distance")
			|| uses(src, "apply_fog")
			|| uses(src, "total_fog_value")
			|| uses(src, "FogColor")
			|| uses(src, "FogEnvironmentalStart")
			|| uses(src, "FogEnvironmentalEnd")
			|| uses(src, "FogRenderDistanceStart")
			|| uses(src, "FogRenderDistanceEnd");
	}

	private boolean needsGlobals(String src) {
		return uses(src, "ScreenSize")
			|| uses(src, "GlintAlpha")
			|| uses(src, "GameTime")
			|| uses(src, "MenuBlurRadius");
	}

	private boolean needsDynamic(String src) {
		return uses(src, "ModelViewMat")
			|| uses(src, "ColorModulator")
			|| uses(src, "ModelOffset")
			|| uses(src, "TextureMat")
			|| (!lineWidthAttribute && uses(src, "LineWidth"));
	}

	private static boolean hasImport(String src, String file) {
		return src.contains(file);
	}

	private static boolean uses(String src, String ident) {
		return Pattern.compile("\\b" + ident + "\\b").matcher(src).find();
	}
}
