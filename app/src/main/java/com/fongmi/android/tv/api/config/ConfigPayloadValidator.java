package com.fongmi.android.tv.api.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Validate payload shape before replacing a working cached configuration. */
final class ConfigPayloadValidator {
    private static final String[] VOD_ARRAYS = {"sites", "lives", "parses", "rules", "flags", "ads", "headers", "proxy", "hosts", "doh"};
    private static final String[] LIVE_ARRAYS = {"lives", "rules", "ads", "headers", "proxy", "hosts"};

    static void cachedVod(JsonObject object) {
        if (!depot(object)) vod(object);
    }

    static void cachedLive(JsonObject object) {
        if (!depot(object)) live(object);
    }

    private static boolean depot(JsonObject object) {
        rejectMessage(object);
        if (!object.has("urls")) return false;
        JsonElement urls = object.get("urls");
        if (!urls.isJsonArray() || urls.getAsJsonArray().isEmpty()) throw invalid();
        for (JsonElement entry : urls.getAsJsonArray()) {
            if (!depotUrl(entry).isEmpty()) return true;
        }
        throw invalid();
    }

    // A broken mirror must neither become a request nor hide its usable siblings.
    static String depotUrl(JsonElement entry) {
        if (!entry.isJsonObject()) return "";
        JsonElement url = entry.getAsJsonObject().get("url");
        if (url == null || !url.isJsonPrimitive() || !url.getAsJsonPrimitive().isString()) return "";
        return url.getAsString().trim();
    }

    static void vod(JsonObject object) {
        rejectMessage(object);
        JsonObject root = object;
        if (object.has("video")) {
            if (!object.get("video").isJsonObject()) throw invalid();
            root = object.getAsJsonObject("video");
            rejectMessage(root);
            // Validate inherited defaults before accepting a download or cache hit.
            // Only lives is additive. Other inner fields replace the outer ones.
            JsonObject effective = new JsonObject();
            for (String key : VOD_ARRAYS) {
                JsonElement value = root.has(key) ? root.get(key) : object.get(key);
                if (value != null) effective.add(key, value);
            }
            root = effective;
        }
        boolean found = arrays(root, VOD_ARRAYS);
        // A non-empty list of unaddressable sites cannot replace working cached sites.
        JsonElement sites = root.get("sites");
        if (sites != null && sites.isJsonArray() && !sites.getAsJsonArray().isEmpty()) {
            boolean usable = false;
            for (JsonElement site : sites.getAsJsonArray()) {
                if (siteKey(site.getAsJsonObject()).isEmpty()) continue;
                usable = true;
                break;
            }
            if (!usable) throw invalid();
        }
        // Outer live sources are parsed too, even when the wrapped video already has sites.
        if (root != object) found = arrays(object, new String[]{"lives"}) || found;
        if (!found) throw invalid();
    }

    static String siteKey(JsonObject site) {
        JsonElement api = site.get("api");
        if (api != null && !api.isJsonNull()
                && (!api.isJsonPrimitive() || !api.getAsJsonPrimitive().isString())) return "";
        JsonElement key = site.get("key");
        if (key == null || !key.isJsonPrimitive() || key.getAsJsonPrimitive().isBoolean()) return "";
        return key.getAsString().trim();
    }

    static void live(JsonObject object) {
        rejectMessage(object);
        if (!arrays(object, LIVE_ARRAYS)) throw invalid();
    }

    private static void rejectMessage(JsonObject object) {
        if (!object.has("msg")) return;
        JsonElement msg = object.get("msg");
        if (msg != null && msg.isJsonPrimitive() && msg.getAsJsonPrimitive().isString()) {
            String detail = msg.getAsString().replaceAll("\\s+", " ").trim();
            if (!detail.isEmpty()) {
                if (detail.length() > 120) detail = detail.substring(0, 120) + "...";
                throw new IllegalStateException("Invalid configuration payload (" + detail + "); keeping cached configuration");
            }
        }
        throw invalid();
    }

    private static boolean arrays(JsonObject object, String[] keys) {
        boolean found = false;
        for (String key : keys) {
            JsonElement value = object.get(key);
            if (value == null || value.isJsonNull()) continue;
            if (!value.isJsonArray()) throw invalid();
            boolean objects = key.equals("sites") || key.equals("lives") || key.equals("parses")
                    || key.equals("rules") || key.equals("doh") || key.equals("headers") || key.equals("proxy");
            for (JsonElement entry : value.getAsJsonArray()) {
                if (objects ? !entry.isJsonObject() : !entry.isJsonPrimitive()) throw invalid();
                if (key.equals("lives")) {
                    JsonElement name = entry.getAsJsonObject().get("name");
                    if (name != null && !name.isJsonNull() && !name.isJsonPrimitive()) throw invalid();
                }
                if (key.equals("proxy")) validateProxy(entry.getAsJsonObject());
            }
            found = true;
        }
        return found;
    }

    private static void validateProxy(JsonObject rule) {
        for (String key : new String[]{"hosts", "urls"}) {
            JsonElement value = rule.get(key);
            if (value == null || value.isJsonNull()) continue;
            if (!value.isJsonArray()) throw invalid();
            for (JsonElement entry : value.getAsJsonArray()) {
                if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()
                        || entry.getAsString().trim().isEmpty()) throw invalid();
                if (key.equals("urls")) {
                    try {
                        java.net.URI url = java.net.URI.create(entry.getAsString());
                        String authority = url.getRawAuthority();
                        if (authority == null) throw invalid();
                        int colon = authority.lastIndexOf(':');
                        if (colon > Math.max(authority.lastIndexOf('@'), authority.lastIndexOf(']'))) {
                            String port = authority.substring(colon + 1);
                            if (!port.matches("[0-9]+")) throw invalid();
                            int number = Integer.parseInt(port);
                            if (number < 1 || number > 65535) throw invalid();
                        }
                    } catch (IllegalArgumentException error) {
                        throw invalid();
                    }
                }
            }
        }
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("Invalid configuration payload; keeping cached configuration");
    }
}
