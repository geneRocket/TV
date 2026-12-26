package com.github.catvod.utils;

import android.content.SharedPreferences;

import androidx.preference.PreferenceManager;

import com.github.catvod.Init;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.ToNumberPolicy;
import com.google.gson.internal.LazilyParsedNumber;
import com.google.gson.reflect.TypeToken;

import java.io.File;
import java.util.Map;
import java.util.LinkedHashMap;

public class Prefers {

    public static SharedPreferences getPrefers() {
        return PreferenceManager.getDefaultSharedPreferences(Init.context());
    }

    public static String getString(String key) {
        return getString(key, "");
    }

    public static String getString(String key, String defaultValue) {
        try {
            return getPrefers().getString(key, defaultValue);
        } catch (Exception e) {
            return defaultValue;
        }
    }

    public static int getInt(String key) {
        return getInt(key, 0);
    }

    public static int getInt(String key, int defaultValue) {
        try {
            return getPrefers().getInt(key, defaultValue);
        } catch (Exception e) {
            return defaultValue;
        }
    }

    public static float getFloat(String key) {
        return getFloat(key, 0f);
    }

    public static float getFloat(String key, float defaultValue) {
        SharedPreferences preferences = getPrefers();
        try {
            return preferences.getFloat(key, defaultValue);
        } catch (ClassCastException e) {
            Object value = preferences.getAll().get(key);
            if (!(value instanceof Number)) return defaultValue;
            float result = ((Number) value).floatValue();
            preferences.edit().putFloat(key, result).apply();
            return result;
        } catch (Exception e) {
            return defaultValue;
        }
    }

    public static boolean getBoolean(String key) {
        return getBoolean(key, false);
    }

    public static boolean getBoolean(String key, boolean defaultValue) {
        try {
            return getPrefers().getBoolean(key, defaultValue);
        } catch (Exception e) {
            return defaultValue;
        }
    }

    public static void put(String key, Object obj) {
        SharedPreferences.Editor editor = getPrefers().edit();
        if (put(editor, key, obj)) editor.apply();
    }

    private static boolean put(SharedPreferences.Editor editor, String key, Object obj) {
        if (obj == null) return false;
        if (obj instanceof String) {
            editor.putString(key, (String) obj);
        } else if (obj instanceof Boolean) {
            editor.putBoolean(key, (Boolean) obj);
        } else if (obj instanceof Float) {
            editor.putFloat(key, (Float) obj);
        } else if (obj instanceof Integer) {
            editor.putInt(key, (Integer) obj);
        } else if (obj instanceof Long) {
            editor.putLong(key, (Long) obj);
        } else if (obj instanceof LazilyParsedNumber) {
            editor.putInt(key, ((LazilyParsedNumber) obj).intValue());
        } else return false;
        return true;
    }

    public static void remove(String key) {
        getPrefers().edit().remove(key).apply();
    }

    public static void backup(File file) {
        Path.write(file, new Gson().toJson(getPrefers().getAll()).getBytes());
    }

    public static void restore(File file) {
        Map<String, Object> values = readBackup(file);
        SharedPreferences preferences = getPrefers();
        Map<String, ?> previous = preferences.getAll();
        SharedPreferences.Editor editor = preferences.edit();
        SharedPreferences.Editor rollback = preferences.edit();
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String key = entry.getKey();
            if (!put(editor, key, entry.getValue())) throw new IllegalArgumentException("Unsupported preference");
            if (!previous.containsKey(key)) rollback.remove(key);
            else if (!put(rollback, key, previous.get(key))) throw new IllegalStateException("Cannot preserve preference");
        }
        try {
            // SharedPreferences updates memory even when writing to disk fails.
            if (!editor.commit()) throw new IllegalStateException("Cannot persist restored preferences");
        } catch (RuntimeException failure) {
            if (!rollback.commit()) throw new IllegalStateException("Preference rollback failed", failure);
            throw failure;
        }
    }

    public static boolean validateBackup(File file) {
        try {
            readBackup(file);
            return true;
        } catch (Exception error) {
            return false;
        }
    }

    private static Map<String, Object> readBackup(File file) {
        Gson gson = new GsonBuilder().setObjectToNumberStrategy(ToNumberPolicy.LAZILY_PARSED_NUMBER).create();
        Map<String, Object> map = gson.fromJson(Path.read(file), new TypeToken<Map<String, Object>>() {}.getType());
        if (map == null) throw new IllegalArgumentException("Invalid backup preferences");
        Map<String, Object> converted = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : map.entrySet()) converted.put(entry.getKey(), convert(entry));
        return converted;
    }

    private static Object convert(Map.Entry<String, ?> entry) {
        Object value = entry.getValue();
        if (value instanceof String || value instanceof Boolean) return value;
        if (!(value instanceof LazilyParsedNumber)) throw new IllegalArgumentException("Unsupported backup value");
        String number = value.toString();
        if (number.contains(".") || number.contains("e") || number.contains("E")) return Float.parseFloat(number);
        try {
            return Integer.parseInt(number);
        } catch (NumberFormatException ignored) {
            return Long.parseLong(number);
        }
    }
}
