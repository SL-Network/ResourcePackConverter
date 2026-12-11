package com.agentdid127.resourcepack.library.utilities;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Append-only writer for pack-root {@code conversion_review.json}.
 * Shared by forwards and backwards so a finding is a review, not a hard failure.
 */
public final class ReviewFindings {
    private ReviewFindings() {
    }

    public static JsonObject finding(String id, String msg, List<String> examples) {
        JsonObject finding = new JsonObject();
        finding.addProperty("level", "review");
        finding.addProperty("id", id);
        finding.addProperty("msg", msg);
        if (examples != null && !examples.isEmpty()) {
            JsonArray arr = new JsonArray();
            int limit = Math.min(examples.size(), 16);
            for (int i = 0; i < limit; i++) {
                arr.add(examples.get(i));
            }
            finding.add("examples", arr);
            finding.addProperty("count", examples.size());
        }
        return finding;
    }

    public static void append(Path packRoot, Gson gson, List<JsonObject> findings) throws IOException {
        if (findings == null || findings.isEmpty()) {
            return;
        }
        Path reviewPath = packRoot.resolve("conversion_review.json");
        JsonObject root;
        JsonArray arr;
        if (Files.exists(reviewPath)) {
            root = JsonUtil.readJson(gson, reviewPath);
            if (root == null) {
                root = new JsonObject();
            }
            if (root.has("findings") && root.get("findings").isJsonArray()) {
                arr = root.getAsJsonArray("findings");
            } else {
                arr = new JsonArray();
                root.add("findings", arr);
            }
        } else {
            root = new JsonObject();
            arr = new JsonArray();
            root.add("findings", arr);
        }
        for (JsonObject finding : findings) {
            arr.add(finding);
        }
        JsonUtil.writeJson(gson, reviewPath, root);
    }
}
