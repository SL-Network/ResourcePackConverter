package com.agentdid127.resourcepack.backwards.impl;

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
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 1.17 loads {@code shaders/core} and unloads the whole pack when a shader uses
 * {@code #moj_import} or a {@code minecraft:} include the old renderer does not
 * have. 1.16.2 ignores that folder. Delete the pack's core/post/include trees
 * so the client keeps vanilla shaders.
 */
public class IncompatibleCoreShaderStripper1_17 extends Converter {
    private static final String[] SHADER_SUBDIRS = {"core", "post", "include"};
    private final int to;

    public IncompatibleCoreShaderStripper1_17(PackConverter packConverter, int to) {
        super(packConverter);
        this.to = to;
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        // 1.17 and older reject #moj_import. 1.18–1.21 still reject namespaced
        // includes (#moj_import <minecraft:…>) and 1.21.2 post_effect trees.
        return to < Util.getVersionProtocol(gson, "1.21.6");
    }

    @Override
    public void convert(Pack pack) throws IOException {
        Path shaders = pack.getWorkingPath().resolve("assets/minecraft/shaders".replace("/", File.separator));
        Path postEffect = pack.getWorkingPath().resolve("assets/minecraft/post_effect".replace("/", File.separator));
        if (!Files.isDirectory(shaders) && !Files.isDirectory(postEffect)) {
            return;
        }
        boolean legacyIncludes = to <= Util.getVersionProtocol(packConverter.getGson(), "1.17.1")
                && (contains(shaders, "#moj_import") || includeUsesMinecraftNamespace(shaders));
        boolean namespacedImport = to <= Util.getVersionProtocol(packConverter.getGson(), "1.21.1")
                && contains(shaders, "#moj_import <minecraft:");
        boolean postEffectTree = to <= Util.getVersionProtocol(packConverter.getGson(), "1.21.1")
                && Files.isDirectory(postEffect);
        boolean modernGlsl = to < Util.getVersionProtocol(packConverter.getGson(), "1.21.6")
                && contains(shaders, "#version 330", "layout(std140)");
        if (!legacyIncludes && !namespacedImport && !postEffectTree && !modernGlsl) {
            return;
        }
        List<String> removed = new ArrayList<String>();
        for (String sub : SHADER_SUBDIRS) {
            Path dir = shaders.resolve(sub);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            FileUtil.deleteDirectoryAndContents(dir);
            removed.add("shaders/" + sub + "/");
            Logger.log("Removed pack shaders/" + sub + "/ — shader overrides the target cannot compile");
        }
        if (postEffectTree) {
            FileUtil.deleteDirectoryAndContents(postEffect);
            removed.add("post_effect/");
            Logger.log("Removed post_effect/ — 1.21.2+ post chains do not load on 1.21.1 or older");
        }
        if (removed.isEmpty()) {
            return;
        }
        boolean legacy = to <= Util.getVersionProtocol(packConverter.getGson(), "1.17.1");
        JsonObject finding = ReviewFindings.finding(
                legacy ? "core_shaders_stripped_1_17" : "shader_overrides_stripped",
                legacy
                        ? "Removed pack-provided shaders (" + join(removed)
                        + ") when converting to 1.17 or older: #moj_import and minecraft: includes "
                        + "fail shader reload and the client unloads the pack. Vanilla shaders are used instead."
                        : "Removed pack-provided shaders (" + join(removed)
                        + ") that this target cannot compile. Vanilla shaders are used instead.",
                removed);
        ReviewFindings.append(pack.getWorkingPath(), packConverter.getGson(), Collections.singletonList(finding));
    }

    private static boolean contains(Path shaders, String... needles) throws IOException {
        if (!Files.isDirectory(shaders)) {
            return false;
        }
        final boolean[] found = new boolean[] {false};
        Files.walkFileTree(shaders, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String name = file.getFileName().toString();
                if (!name.endsWith(".vsh") && !name.endsWith(".fsh") && !name.endsWith(".glsl")
                        && !name.endsWith(".json")) {
                    return FileVisitResult.CONTINUE;
                }
                String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                for (String needle : needles) {
                    if (text.contains(needle)) {
                        found[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return found[0];
    }

    /** {@code #include} of a {@code minecraft:} path. Ignores {@code minecraft:main} render targets. */
    private static boolean includeUsesMinecraftNamespace(Path shaders) throws IOException {
        if (!Files.isDirectory(shaders)) {
            return false;
        }
        final boolean[] found = new boolean[] {false};
        Files.walkFileTree(shaders, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String name = file.getFileName().toString();
                if (!name.endsWith(".vsh") && !name.endsWith(".fsh") && !name.endsWith(".glsl")
                        && !name.endsWith(".json")) {
                    return FileVisitResult.CONTINUE;
                }
                String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
                int from = 0;
                while (from < text.length()) {
                    int lineEnd = text.indexOf('\n', from);
                    if (lineEnd < 0) {
                        lineEnd = text.length();
                    }
                    String line = text.substring(from, lineEnd);
                    if (line.contains("#include") && line.contains("minecraft:")) {
                        found[0] = true;
                        return FileVisitResult.TERMINATE;
                    }
                    from = lineEnd + 1;
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return found[0];
    }

    private static String join(List<String> parts) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(parts.get(i));
        }
        return builder.toString();
    }
}
