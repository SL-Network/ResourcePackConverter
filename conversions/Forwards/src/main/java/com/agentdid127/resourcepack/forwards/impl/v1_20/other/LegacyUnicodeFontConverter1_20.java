package com.agentdid127.resourcepack.forwards.impl.v1_20.other;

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

/**
 * 1.20 replaced the {@code legacy_unicode} font provider with a reference to
 * {@code minecraft:include/unifont}. Leaving the old provider makes the client
 * throw {@code Unknown element name:legacy_unicode} and drop the font file.
 */
public class LegacyUnicodeFontConverter1_20 extends Converter {
    public LegacyUnicodeFontConverter1_20(PackConverter packConverter) {
        super(packConverter);
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        return to >= Util.getVersionProtocol(gson, "1.20");
    }

    @Override
    public void convert(Pack pack) throws IOException {
        Path assets = pack.getWorkingPath().resolve("assets");
        if (!Files.isDirectory(assets)) {
            return;
        }
        Gson gson = packConverter.getGson();
        int[] replaced = {0};
        Files.walkFileTree(assets, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (!isFontJson(file)) {
                    return FileVisitResult.CONTINUE;
                }
                try {
                    if (replaceLegacyUnicode(gson, file)) {
                        replaced[0]++;
                    }
                } catch (IOException ignored) {
                    // Best-effort per font file.
                }
                return FileVisitResult.CONTINUE;
            }
        });
        if (replaced[0] > 0) {
            Logger.log("Replaced legacy_unicode font provider in " + replaced[0] + " file(s)");
        }
    }

    private static boolean isFontJson(Path file) {
        if (!file.getFileName().toString().endsWith(".json")) {
            return false;
        }
        Path parent = file.getParent();
        return parent != null && parent.getFileName() != null && "font".equals(parent.getFileName().toString());
    }

    static boolean replaceLegacyUnicode(Gson gson, Path file) throws IOException {
        JsonObject root = JsonUtil.readJson(gson, file);
        if (root == null || !root.has("providers") || !root.get("providers").isJsonArray()) {
            return false;
        }
        JsonArray providers = root.getAsJsonArray("providers");
        boolean changed = false;
        for (int i = 0; i < providers.size(); i++) {
            JsonElement element = providers.get(i);
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject provider = element.getAsJsonObject();
            if (!provider.has("type") || !provider.get("type").isJsonPrimitive()) {
                continue;
            }
            String type = provider.get("type").getAsString();
            int colon = type.indexOf(':');
            String name = colon >= 0 ? type.substring(colon + 1) : type;
            if (!"legacy_unicode".equals(name)) {
                continue;
            }
            JsonObject reference = new JsonObject();
            reference.addProperty("type", "reference");
            reference.addProperty("id", "minecraft:include/unifont");
            providers.set(i, reference);
            changed = true;
        }
        if (changed) {
            JsonUtil.writeJson(gson, file, root);
        }
        return changed;
    }
}
