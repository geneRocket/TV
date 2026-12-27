package com.fongmi.android.tv.api.config;
import com.fongmi.android.tv.utils.TextValues;
import com.fongmi.android.tv.bean.Config;
import com.github.catvod.utils.Json;
import com.google.gson.*;
import java.util.*;
/** Pure payload merge policy. Never publishes runtime state or writes configuration. */
final class ConfigMerger {
    /** Resolve a wrapped document once, keeping outer defaults and both live lists. */
    static JsonObject unwrap(JsonObject source) {
        if (!source.has("video")) return source;
        JsonObject video = source.getAsJsonObject("video");
        JsonObject result = source.deepCopy();
        result.remove("video");
        for (Map.Entry<String, JsonElement> entry : video.entrySet()) {
            if (!entry.getKey().equals("lives")) result.add(entry.getKey(), entry.getValue().deepCopy());
        }
        result.remove("lives");
        lives(result, source);
        lives(result, video);
        ConfigPayloadValidator.vod(result);
        return result;
    }

    static void vod(JsonObject target, JsonObject source, Config config) {
        JsonObject root = unwrap(source);
        mergeSites(target, root, config);
        lives(target, root);
        appendArray(target, root, "parses");
        appendArray(target, root, "rules");
        appendArray(target, root, "doh");
        appendArray(target, root, "headers");
        appendArray(target, root, "proxy");
        appendArray(target, root, "hosts");
        appendArray(target, root, "flags");
        appendArray(target, root, "ads");
        copyIfEmpty(target, root, "notice");
        copyIfEmpty(target, root, "logo");
        copyIfEmpty(target, root, "wallpaper");
        copyIfEmpty(target, root, "spider");
    }

    private static void mergeSites(JsonObject target, JsonObject source, Config config) {
        String spider = Json.safeString(source, "spider");
        List<JsonElement> sites = Json.safeListElement(source, "sites");
        if (!target.has("sites")) target.add("sites", new JsonArray());
        JsonArray targetSites = target.getAsJsonArray("sites");
        for (JsonElement element : sites) {
            JsonObject item = element.getAsJsonObject().deepCopy();
            String api = Json.safeString(item, "api");
            String jar = Json.safeString(item, "jar");
            String key = ConfigPayloadValidator.siteKey(item);
            if (key.isEmpty()) continue;
            if (TextValues.isEmpty(jar) && api.startsWith("csp_")) item.addProperty("jar", spider);
            item.addProperty("key", VodConfig.siteKey(config.getId(), key));
            targetSites.add(item);
        }
    }

    private static void appendArray(JsonObject target, JsonObject source, String key) {
        if (!source.has(key) || source.get(key).isJsonNull()) return;
        if (!target.has(key)) target.add(key, new JsonArray());
        JsonArray targetArray = target.getAsJsonArray(key);
        for (JsonElement element : source.getAsJsonArray(key)) targetArray.add(element.deepCopy());
    }

    private static void copyIfEmpty(JsonObject target, JsonObject source, String key) {
        if (hasValue(target, key)) return;
        if (hasValue(source, key)) target.add(key, source.get(key).deepCopy());
    }

    private static boolean hasValue(JsonObject object, String key) {
        if (!object.has(key) || object.get(key).isJsonNull()) return false;
        JsonElement element = object.get(key);
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            return !element.getAsString().trim().isEmpty();
        }
        return true;
    }

    static void lives(JsonObject target, JsonObject source) {
        if (!source.has("lives") || source.get("lives").isJsonNull()) return;
        String spider = Json.safeString(source, "spider");
        JsonArray lives = source.getAsJsonArray("lives");
        if (!target.has("lives")) target.add("lives", new JsonArray());
        JsonArray targetLives = target.getAsJsonArray("lives");
        Map<String, JsonObject> existing = new LinkedHashMap<>();
        for (JsonElement entry : targetLives) {
            JsonObject live = entry.getAsJsonObject();
            existing.putIfAbsent(Json.safeString(live, "name"), live);
        }
        Set<String> local = new HashSet<>();
        for (JsonElement element : lives) {
            JsonObject item = element.getAsJsonObject().deepCopy();
            String api = Json.safeString(item, "api");
            String jar = Json.safeString(item, "jar");
            if (jar.isEmpty() && api.startsWith("csp_")) item.addProperty("jar", spider);
            // Keep the first definition inside one document. Distinct sources
            // from another document must not replace its settings or disappear.
            String name = Json.safeString(item, "name");
            if (!local.add(name)) continue;
            String candidate = name;
            int index = 2;
            while (existing.containsKey(candidate) && !existing.get(candidate).equals(item)) {
                candidate = name + " (" + index++ + ")";
                item.addProperty("name", candidate);
            }
            if (existing.putIfAbsent(candidate, item) == null) targetLives.add(item);
        }
    }
    // Text playlists are installed independently of the merged JSON document.
    // Reserve declared names as well so a generated suffix cannot hide another entry.
    static void reservePlaylistNames(JsonObject object, Set<String> playlists) {
        if (playlists.isEmpty() || !object.has("lives") || object.get("lives").isJsonNull()) return;
        Set<String> used = new HashSet<>(playlists);
        JsonArray lives = object.getAsJsonArray("lives");
        for (JsonElement entry : lives) used.add(Json.safeString(entry.getAsJsonObject(), "name"));
        for (JsonElement entry : lives) {
            JsonObject live = entry.getAsJsonObject();
            String name = Json.safeString(live, "name");
            if (!playlists.contains(name)) continue;
            int index = 2;
            String candidate;
            do candidate = name + " (" + index++ + ")"; while (!used.add(candidate));
            live.addProperty("name", candidate);
        }
    }

    static void live(JsonObject target, JsonObject source) {
        lives(target, source);
        for (String key : new String[]{"rules","headers","proxy","hosts","ads"}) appendArray(target,source,key);
    }
}
