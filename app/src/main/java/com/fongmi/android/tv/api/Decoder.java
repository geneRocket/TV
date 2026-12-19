package com.fongmi.android.tv.api;

import android.util.Base64;

import com.fongmi.android.tv.api.loader.JarCache;
import com.fongmi.android.tv.utils.ThreadPools;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Asset;
import com.github.catvod.utils.Json;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Util;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public class Decoder {

    private static final Pattern JS_URI = Pattern.compile("\"(\\.|\\.\\.)/(.?|.+?)\\.js\\?(.?|.+?)\"");
    private static final Pattern JSON_URI = Pattern.compile("(?:data-url|href)=\"([^\"]+?\\.json(?:[^\"]*)?)\"");

    public static String getJson(String url) throws Exception {
        String key = getKey(url);
        url = stripOptions(url);
        String data = getData(url);
        if (data.isEmpty()) throw new Exception();
        if (Json.valid(data)) return fix(url, data);
        LinkedJson json = getJsonFromHtml(url, data, Decoder::getData);
        if (json != null) return fix(json.url, json.data);
        if (data.contains("**")) data = base64(data);
        if (data.startsWith("2423")) data = cbc(data);
        if (key.length() > 0) data = ecb(data, key);
        return fix(url, data);
    }

    private static String stripOptions(String url) {
        if (url == null) return "";
        int index = url.indexOf(';');
        return index < 0 ? url : url.substring(0, index);
    }

    private static String getKey(String url) {
        if (url == null) return "";
        String[] parts = url.split(";");
        return parts.length > 2 ? parts[2] : "";
    }

    private static String fix(String url, String data) {
        url = UrlUtil.convert(url);
        Matcher matcher = JS_URI.matcher(data);
        while (matcher.find()) data = replace(url, data, matcher.group());
        if (data.contains("../")) data = data.replace("../", UrlUtil.resolve(url, "../"));
        if (data.contains("./")) data = data.replace("./", UrlUtil.resolve(url, "./"));
        if (data.contains("__JS1__")) data = data.replace("__JS1__", "./");
        if (data.contains("__JS2__")) data = data.replace("__JS2__", "../");
        return data;
    }

    private static String replace(String url, String data, String ext) {
        String t = ext.replace("\"./", "\"" + UrlUtil.resolve(url, "./"));
        t = t.replace("\"../", "\"" + UrlUtil.resolve(url, "../"));
        t = t.replace("./", "__JS1__").replace("../", "__JS2__");
        return data.replace(ext, t);
    }

    public static String getExt(String ext) {
        try {
            return base64(getData(ext.substring(4)));
        } catch (Exception ignored) {
            return "";
        }
    }

    public static File getSpider(String url) {
        File file = Path.jar(url);
        try {
            String data = extract(getData(url.substring(4)));
            if (!data.isEmpty()) JarCache.replace(file, Base64.decode(data, Base64.DEFAULT), "");
        } catch (Exception error) {
            ThreadPools.log(error, "Spider JAR decode failed.");
        }
        return file;
    }

    private static String getData(String url) {
        if (url.startsWith("file")) return Path.read(url);
        if (url.startsWith("assets")) return Asset.read(url);
        if (url.startsWith("http")) return OkHttp.string(url, 15000);
        return "";
    }

    static final class LinkedJson {
        final String url;
        final String data;

        LinkedJson(String url, String data) {
            this.url = url;
            this.data = data;
        }
    }

    static LinkedJson getJsonFromHtml(String url, String data, Function<String, String> loader) {
        Matcher matcher = JSON_URI.matcher(data);
        while (matcher.find()) {
            String linkedUrl;
            try {
                linkedUrl = URI.create(url).resolve(matcher.group(1)).toString();
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            String text = loader.apply(linkedUrl);
            if (text == null) continue;
            try {
                if (JsonParser.parseString(text).isJsonObject()) return new LinkedJson(linkedUrl, text);
            } catch (JsonParseException ignored) {
            }
        }
        return null;
    }

    private static String ecb(String data, String key) throws Exception {
        SecretKeySpec spec = new SecretKeySpec(padEnd(key).getBytes(), "AES");
        Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, spec);
        return new String(cipher.doFinal(Util.hex2byte(data)), StandardCharsets.UTF_8);
    }

    private static String cbc(String data) throws Exception {
        String decode = new String(Util.hex2byte(data)).toLowerCase();
        String key = padEnd(decode.substring(decode.indexOf("$#") + 2, decode.indexOf("#$")));
        String iv = padEnd(decode.substring(decode.length() - 13));
        SecretKeySpec keySpec = new SecretKeySpec(key.getBytes(), "AES");
        IvParameterSpec ivSpec = new IvParameterSpec(iv.getBytes());
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec);
        data = data.substring(data.indexOf("2324") + 4, data.length() - 26);
        byte[] decryptData = cipher.doFinal(Util.hex2byte(data));
        return new String(decryptData, StandardCharsets.UTF_8);
    }

    private static String base64(String data) {
        String extract = extract(data);
        if (extract.isEmpty()) return data;
        return new String(Base64.decode(extract, Base64.DEFAULT));
    }

    private static String extract(String data) {
        Matcher matcher = Pattern.compile("[A-Za-z0-9]{8}\\*\\*").matcher(data);
        return matcher.find() ? data.substring(data.indexOf(matcher.group()) + 10) : "";
    }

    private static String padEnd(String key) {
        return key + "0000000000000000".substring(key.length());
    }
}
