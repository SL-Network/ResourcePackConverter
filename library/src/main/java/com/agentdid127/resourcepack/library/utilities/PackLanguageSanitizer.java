package com.agentdid127.resourcepack.library.utilities;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.Locale;
import java.util.Map;

/**
 * 1.13+ reads {@code pack.mcmeta} {@code language} as a map of language code to
 * {@code {region, name, bidirectional}}. A wrapper object such as
 * {@code LANG_COUNTRY} has no string {@code region}, and the client reports
 * "Missing region, expected to find a string". Flatten real definitions and
 * drop the wrappers. Do not invent a language the pack did not define.
 */
public final class PackLanguageSanitizer {
    private PackLanguageSanitizer() {
    }

    public static void sanitize(JsonObject root) {
        if (root == null || !root.has("language") || !root.get("language").isJsonObject()) {
            return;
        }
        JsonObject flat = new JsonObject();
        collect(root.getAsJsonObject("language"), flat);
        if (flat.size() == 0) {
            root.remove("language");
            return;
        }
        root.add("language", flat);
    }

    private static void collect(JsonObject object, JsonObject out) {
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (!entry.getValue().isJsonObject()) {
                continue;
            }
            JsonObject child = entry.getValue().getAsJsonObject();
            if (isLanguageDef(child)) {
                JsonObject def = new JsonObject();
                def.addProperty("name", child.get("name").getAsString());
                def.addProperty("region", child.get("region").getAsString());
                boolean bidirectional = child.has("bidirectional")
                        && child.get("bidirectional").isJsonPrimitive()
                        && child.get("bidirectional").getAsJsonPrimitive().isBoolean()
                        && child.get("bidirectional").getAsBoolean();
                def.addProperty("bidirectional", bidirectional);
                out.add(entry.getKey().toLowerCase(Locale.ROOT), def);
            } else {
                collect(child, out);
            }
        }
    }

    private static boolean isLanguageDef(JsonObject object) {
        return stringField(object, "region") && stringField(object, "name");
    }

    private static boolean stringField(JsonObject object, String name) {
        return object.has(name)
                && object.get(name).isJsonPrimitive()
                && object.get(name).getAsJsonPrimitive().isString();
    }
}
