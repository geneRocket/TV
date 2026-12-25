package com.fongmi.android.tv.player.engine;

import androidx.media3.common.C;

import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.player.PlayerType;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.List;

/** Parses libmpv's track-list JSON into application Track models. */
final class MpvTrackList {

    private MpvTrackList() {}

    static List<Track> parse(String json) {
        List<Track> result = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return result;
        try {
            JsonArray array = JsonParser.parseString(json).getAsJsonArray();
            for (JsonElement element : array) {
                if (!element.isJsonObject()) continue;
                JsonObject obj = element.getAsJsonObject();
                int id = getInt(obj, "id", -1);
                if (id < 0) continue;
                int type = mapType(getString(obj, "type"));
                if (type == C.TRACK_TYPE_UNKNOWN) continue;
                Track track = new Track(type, buildName(obj, type, id));
                track.setPlayer(PlayerType.MPV);
                track.setGroup(0);
                track.setTrack(id);
                track.setSelected(getBoolean(obj, "selected"));
                result.add(track);
            }
        } catch (RuntimeException ignored) {
        }
        return result;
    }

    private static int mapType(String type) {
        switch (type) {
            case "video": return C.TRACK_TYPE_VIDEO;
            case "audio": return C.TRACK_TYPE_AUDIO;
            case "sub": return C.TRACK_TYPE_TEXT;
            default: return C.TRACK_TYPE_UNKNOWN;
        }
    }

    private static String buildName(JsonObject obj, int type, int id) {
        StringBuilder name = new StringBuilder();
        String title = getString(obj, "title");
        String lang = getString(obj, "lang");
        String codec = getString(obj, "codec");
        if (!title.isEmpty()) name.append(title);
        if (!lang.isEmpty()) {
            if (name.length() > 0) name.append(" · ");
            name.append(lang);
        }
        if (type == C.TRACK_TYPE_VIDEO) {
            int w = getInt(obj, "demux-w", 0);
            int h = getInt(obj, "demux-h", 0);
            if (w > 0 && h > 0) {
                if (name.length() > 0) name.append(" · ");
                name.append(w).append("x").append(h);
            }
        }
        if (!codec.isEmpty()) {
            if (name.length() > 0) name.append(" · ");
            name.append(codec);
        }
        return name.length() > 0 ? name.toString() : "Track " + id;
    }

    private static String getString(JsonObject obj, String key) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsString().trim() : "";
    }

    private static int getInt(JsonObject obj, String key, int fallback) {
        if (!obj.has(key) || !obj.get(key).isJsonPrimitive()) return fallback;
        try {
            return obj.get(key).getAsInt();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static boolean getBoolean(JsonObject obj, String key) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() && obj.get(key).getAsBoolean();
    }
}
