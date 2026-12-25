package com.fongmi.android.tv.api.config;

import com.fongmi.android.tv.bean.Depot;
import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.utils.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Recursive depot fetching with injected I/O and validation; no App or runtime-state lookup. */
final class ConfigJsonLoader {
    interface Reader { String read(String url) throws Throwable; }
    interface Source<T> { T read(String url) throws Throwable; }
    private final Reader reader;
    private final Consumer<JsonObject> validator;
    private final Consumer<Depot> register;

    ConfigJsonLoader(Reader reader, Consumer<JsonObject> validator, Consumer<Depot> register) {
        this.reader = reader;
        this.validator = validator;
        this.register = register;
    }

    JsonObject load(String url, int depth) throws Throwable {
        Set<String> path = new HashSet<>();
        path.add(url);
        return load(url, depth, path);
    }

    private JsonObject load(String url, int depth, Set<String> path) throws Throwable {
        ConfigLoadTask.check();
        requireDepth(depth);
        return resolve(JsonParser.parseString(reader.read(url)).getAsJsonObject(), depth, path);
    }

    JsonObject resolve(JsonObject object, int depth) throws Throwable {
        return resolve(object, depth, new HashSet<>());
    }

    private JsonObject resolve(JsonObject object, int depth, Set<String> path) throws Throwable {
        ConfigLoadTask.check();
        requireDepth(depth);
        if (object.has("msg")) throw new IllegalStateException(object.get("msg").getAsString());
        if (!object.has("urls")) {
            validator.accept(object);
            return object;
        }
        return resolveDepot(object, register, path, depth, url -> load(url, depth + 1, path));
    }

    static void requireDepth(int depth) {
        if (depth > 5) throw new IllegalStateException("Too many redirects.");
    }

    static List<Depot> entries(JsonObject object) {
        List<Depot> sources = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        JsonArray entries = object.getAsJsonArray("urls");
        for (JsonElement entry : entries) {
            if (!entry.isJsonObject()) continue;
            JsonObject item = entry.getAsJsonObject();
            String url = Json.safeString(item, "url");
            if (url.isEmpty()) continue;
            Depot depot = new Depot(url, Json.safeString(item, "name"));
            if (seen.add(depot.getUrl())) sources.add(depot);
        }
        return sources;
    }

    static <T> T resolveDepot(JsonObject object, Consumer<Depot> register, Source<T> source) throws Throwable {
        return resolveDepot(object, register, new HashSet<>(), 0, source);
    }

    static <T> T resolveDepot(JsonObject object, Consumer<Depot> register, Set<String> path,
                              int depth, Source<T> source) throws Throwable {
        requireDepth(depth + 1);
        List<Depot> entries = entries(object);
        entries.removeIf(entry -> path.contains(entry.getUrl()));
        ConfigLoadTask.commit(() -> entries.forEach(register));
        Throwable failure = null;
        for (Depot entry : entries) {
            ConfigLoadTask.check();
            String url = entry.getUrl();
            path.add(url);
            try {
                return source.read(url);
            } catch (java.util.concurrent.CancellationException cancelled) {
                throw cancelled;
            } catch (Throwable error) {
                ConfigLoadTask.check();
                failure = error;
                ThreadPools.log(error, "Config depot source failed.");
            } finally {
                path.remove(url);
            }
        }
        if (failure != null) throw failure;
        throw new IllegalStateException("No valid config");
    }
}
