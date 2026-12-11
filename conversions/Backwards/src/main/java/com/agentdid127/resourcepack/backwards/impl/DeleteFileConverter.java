package com.agentdid127.resourcepack.backwards.impl;

import com.agentdid127.resourcepack.library.Converter;
import com.agentdid127.resourcepack.library.PackConverter;
import com.agentdid127.resourcepack.library.pack.Pack;
import com.agentdid127.resourcepack.library.utilities.FileUtil;
import com.agentdid127.resourcepack.library.utilities.JsonUtil;
import com.agentdid127.resourcepack.library.utilities.Util;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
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
import java.util.List;
import java.util.regex.Pattern;

public class DeleteFileConverter extends Converter {
    private final int from;
    private final int to;

    public DeleteFileConverter(PackConverter packConverter, int from, int to) {
        super(packConverter);
        this.from = from;
        this.to = to;
    }

    @Override
    public boolean shouldConvert(Gson gson, int from, int to) {
        return true;
    }

    private final List<Path> jsonPaths = new ArrayList<Path>();
    private final List<String> jsonBodies = new ArrayList<String>();

    @Override
    public void convert(Pack pack) throws IOException {
        Path models = pack.getWorkingPath().resolve("assets/minecraft/models".replace("/", File.separator));
        Path textures = pack.getWorkingPath().resolve("assets/minecraft/textures".replace("/", File.separator));
        indexJson(pack.getWorkingPath().resolve("assets"));
        for (int i = from; i > to; i--) {
            deleteBlocks(models, textures, i);
            deleteItems(models, textures, i);
            deleteEntities(textures, i);
        }

        findFiles(models);
        findFiles(textures);
        if (from >= Util.getVersionProtocol(packConverter.getGson(), "1.19.3")
                && to <= Util.getVersionProtocol(packConverter.getGson(), "1.19.2")) {
            Path atlases = pack.getWorkingPath().resolve("assets/minecraft/atlases".replace("/", File.separator));
            if (atlases.toFile().exists()) {
                FileUtil.deleteDirectoryAndContents(atlases);
            }
        }
    }

    protected void findFiles(Path path) throws IOException {
        if (!path.toFile().exists())
            return;

        File directory = path.toFile();
        File[] filesList = directory.listFiles();

        assert filesList != null;
        for (File file : filesList) {
            if (file.isDirectory()) {
                findFiles(file.toPath());
            }
        }

        filesList = directory.listFiles();
        assert filesList != null;
        if (filesList.length == 0) {
            Files.deleteIfExists(directory.toPath());
        }
    }

    public void deleteBlocks(Path models, Path textures, int version) throws IOException {
        String protocol = Util.getVersionFromProtocol(packConverter.getGson(), version);
        JsonObject blocks = JsonUtil.readJsonResource(packConverter.getGson(), "/backwards/delete/blocks.json");
        if (blocks.has(protocol)) {
            Path blockMPath, blockTPath;
            if (version < Util.getVersionProtocol(packConverter.getGson(), "1.13")) {
                blockMPath = models.resolve("block");
                blockTPath = textures.resolve("blocks");
            } else {
                blockMPath = models.resolve("block");
                blockTPath = textures.resolve("block");
            }

            JsonArray versionBlock = blocks.get(protocol).getAsJsonArray();
            for (JsonElement item : versionBlock) {
                String pathName = item.getAsString();
                deleteIfUnreferenced(blockMPath.resolve(pathName + ".json"), pathName);
                deleteIfUnreferenced(blockTPath.resolve(pathName + ".png"), pathName);
                deleteIfUnreferenced(blockTPath.resolve(pathName + ".png.mcmeta"), pathName);
            }
        }
    }

    public void deleteItems(Path models, Path textures, int version) throws IOException {
        String protocol = Util.getVersionFromProtocol(packConverter.getGson(), version);
        JsonObject items = JsonUtil.readJsonResource(packConverter.getGson(), "/backwards/delete/items.json");
        if (items.has(protocol)) {
            Path itemMPath, itemTPath;
            if (version < Util.getVersionProtocol(packConverter.getGson(), "1.13")) {
                itemMPath = models.resolve("item");
                itemTPath = textures.resolve("items");
            } else {
                itemMPath = models.resolve("item");
                itemTPath = textures.resolve("item");
            }

            JsonArray versionItem = items.get(protocol).getAsJsonArray();
            for (JsonElement item : versionItem) {
                String pathName = item.getAsString();
                deleteIfUnreferenced(itemMPath.resolve(pathName + ".json"), pathName);
                deleteIfUnreferenced(itemTPath.resolve(pathName + ".png"), pathName);
                deleteIfUnreferenced(itemTPath.resolve(pathName + ".png.mcmeta"), pathName);
            }
        }
    }

    public void deleteEntities(Path textures, int version) throws IOException {
        String protocol = Util.getVersionFromProtocol(packConverter.getGson(), version);
        JsonObject entities = JsonUtil.readJsonResource(packConverter.getGson(), "/backwards/delete/entities.json");
        if (entities.has(protocol)) {
            Path entityTPath = textures.resolve("entity");
            JsonArray versionEntity = entities.get(protocol).getAsJsonArray();
            for (JsonElement item : versionEntity) {
                String pathName = item.getAsString();
                deleteIfUnreferenced(entityTPath.resolve(pathName + ".png"), pathName);
                deleteIfUnreferenced(entityTPath.resolve(pathName + ".png.mcmeta"), pathName);
            }
        }
    }

    /**
     * Version delete lists name vanilla files that did not exist yet. A pack may
     * still use that path for its own model or texture (candles, blackstone, …).
     * Leave the file when another json in the pack points at it.
     */
    private void deleteIfUnreferenced(Path candidate, String name) throws IOException {
        if (candidate == null || !candidate.toFile().exists()) {
            return;
        }
        if (referencedElsewhere(candidate, name)) {
            return;
        }
        Files.deleteIfExists(candidate);
    }

    private boolean referencedElsewhere(Path candidate, String name) {
        Pattern pattern = Pattern.compile("(?:minecraft:)?(?:item|items|block|blocks|entity)/"
                + Pattern.quote(name) + "(?![A-Za-z0-9_])");
        for (int i = 0; i < jsonBodies.size(); i++) {
            if (candidate.equals(jsonPaths.get(i))) {
                continue;
            }
            if (pattern.matcher(jsonBodies.get(i)).find()) {
                return true;
            }
        }
        return false;
    }

    private void indexJson(Path assets) throws IOException {
        jsonPaths.clear();
        jsonBodies.clear();
        if (assets == null || !assets.toFile().exists()) {
            return;
        }
        Files.walkFileTree(assets, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (file.toString().endsWith(".json")) {
                    jsonPaths.add(file);
                    jsonBodies.add(new String(Files.readAllBytes(file), StandardCharsets.UTF_8));
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
