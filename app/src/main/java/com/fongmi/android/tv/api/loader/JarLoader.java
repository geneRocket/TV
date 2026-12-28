package com.fongmi.android.tv.api.loader;

import android.content.Context;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.api.Decoder;
import com.fongmi.android.tv.utils.ThreadPools;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderNull;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.InterfaceCache;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Util;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import dalvik.system.DexClassLoader;
import okhttp3.Response;

public class JarLoader {

    private final ConcurrentHashMap<String, DexClassLoader> loaders;
    private final ConcurrentHashMap<String, Method> methods;
    private final ConcurrentHashMap<String, Spider> spiders;
    private final ConcurrentHashMap<String, Object> locks;
    private volatile String routed;

    public JarLoader() {
        loaders = new ConcurrentHashMap<>();
        methods = new ConcurrentHashMap<>();
        spiders = new ConcurrentHashMap<>();
        locks = new ConcurrentHashMap<>();
    }

    public synchronized void clear() {
        for (Spider spider : spiders.values()) ThreadPools.loader().execute(spider::destroy);
        loaders.clear();
        methods.clear();
        spiders.clear();
        locks.clear();
    }

    public synchronized void clear(String key) {
        for (String lockKey : locks.keySet()) {
            if (lockKey.length() > 32 && lockKey.substring(32).equals(key)) {
                locks.remove(lockKey);
            }
        }
        spiders.entrySet().removeIf(entry -> {
            Spider spider = entry.getValue();
            if (spider == null || !key.equals(spider.siteKey)) return false;
            locks.remove(entry.getKey());
            ThreadPools.loader().execute(spider::destroy);
            return true;
        });
    }

    public synchronized void clearSites() {
        // Reopen refreshed archives on configuration reload. Keep the loader and
        // proxy of any live spider still running against the previous archive.
        for (String key : loaders.keySet()) {
            if (locks.keySet().stream().anyMatch(id -> id.startsWith(key + "live:"))) continue;
            loaders.remove(key);
            methods.remove(key);
            locks.remove(key);
        }
        for (String lockKey : locks.keySet()) {
            if (lockKey.length() > 32 && lockKey.substring(32).startsWith("site:")) {
                locks.remove(lockKey);
            }
        }
        spiders.entrySet().removeIf(entry -> {
            Spider spider = entry.getValue();
            if (spider == null || spider.siteKey == null || !spider.siteKey.startsWith("site:")) return false;
            locks.remove(entry.getKey());
            ThreadPools.loader().execute(spider::destroy);
            return true;
        });
    }

    private synchronized Object lockFor(String key) {
        return locks.computeIfAbsent(key, k -> new Object());
    }

    private synchronized boolean ownsLock(String key, Object lock) {
        return locks.get(key) == lock;
    }

    private void load(String key, File file, Object lock) {
        if (Thread.currentThread().isInterrupted()) return;
        if (!ownsLock(key, lock)) return;
        if (!file.exists()) return;
        File jarDir = Path.jar().getAbsoluteFile();
        File loadFile = file.getAbsoluteFile();
        if (!isInsideDir(loadFile, jarDir)) {
            File cached = new File(jarDir, key + ".jar");
            try {
                JarCache.replace(cached, Files.readAllBytes(loadFile.toPath()), "");
                loadFile = cached;
            } catch (IOException error) {
                ThreadPools.log(error, "Cannot cache local JAR.");
                return;
            }
        } else {
            loadFile.setReadOnly();
        }
        String cachePath = jarDir.getAbsolutePath();
        DexClassLoader loader = new DexClassLoader(loadFile.getAbsolutePath(), cachePath, cachePath, App.get().getClassLoader());
        invokeInit(loader);
        Method proxy = getProxy(loader);
        synchronized (this) {
            if (!ownsLock(key, lock)) return;
            if (proxy != null) methods.put(key, proxy);
            loaders.put(key, loader);
        }
    }

    private static boolean isInsideDir(File file, File dir) {
        try {
            String dirPath = dir.getCanonicalPath() + File.separator;
            return file.getCanonicalPath().startsWith(dirPath);
        } catch (IOException ignored) {
            return false;
        }
    }

    private void invokeInit(DexClassLoader loader) {
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Init");
            Method method = clz.getMethod("init", Context.class);
            method.invoke(clz, App.get());
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private Method getProxy(DexClassLoader loader) {
        try {
            Class<?> clz = loader.loadClass("com.github.catvod.spider.Proxy");
            return clz.getMethod("proxy", Map.class);
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return null;
    }

    private boolean download(String key, Object lock, String url, File file, String descriptor, boolean enabled) {
        try {
            String checksum = resolveChecksum(descriptor);
            if (!descriptor.isEmpty() && checksum.isEmpty()) return false;
            // A file that matches the checksum is the requested content, whatever the cache setting.
            if (!checksum.isEmpty() && checksum.equalsIgnoreCase(Util.md5(file))) {
                file.setLastModified(System.currentTimeMillis());
                return true;
            }
            if (enabled && !checksum.isEmpty() && !file.exists() && ownsLock(key, lock)
                    && JarCache.promote(Path.jar(url), file, checksum)) return true;
            byte[] bytes;
            if (url.startsWith("img+")) {
                bytes = Decoder.getSpiderBytes(url);
            } else {
                try (Response response = OkHttp.newCall(url).execute()) {
                    if (response.code() != 200 || response.body() == null) return false;
                    bytes = response.body().bytes();
                }
            }
            synchronized (this) {
                if (!ownsLock(key, lock) || Thread.currentThread().isInterrupted()) return false;
                JarCache.replace(file, bytes, checksum);
            }
            return true;
        } catch (Exception error) {
            ThreadPools.log(error, "JAR download failed.");
            return false;
        }
    }

    private String resolveChecksum(String descriptor) {
        return sanitizeRemoteMd5(descriptor.startsWith("http") ? OkHttp.string(descriptor, 5000) : descriptor);
    }

    public void parseJar(String key, String jar) {
        if (Thread.currentThread().isInterrupted() || loaders.containsKey(key) || jar.isEmpty()) return;
        if (jar.startsWith("assets")) jar = UrlUtil.convert(jar);
        String[] texts = jar.split(";md5;");
        String md5Url = texts.length > 1 ? texts[1].trim() : "";
        String jarUrl = texts[0];
        Object lock = lockFor(key);

        synchronized (lock) {
            if (!ownsLock(key, lock) || Thread.currentThread().isInterrupted() || loaders.containsKey(key)) return;
            if (jarUrl.startsWith("http") || jarUrl.startsWith("img+")) {
                long ttl = InterfaceCache.ttl();
                File file = Path.jar(md5Url.isEmpty() ? jarUrl : jarUrl + ";md5;" + md5Url);
                boolean pinned = !md5Url.isEmpty() && !md5Url.startsWith("http");
                boolean remote = jarUrl.startsWith("http") || jarUrl.startsWith("img+http");
                if (remote && ttl > 0 && file.length() > 0 && (!pinned || md5Url.equalsIgnoreCase(Util.md5(file)))) {
                    load(key, file, lock);
                    if (!pinned && loaders.containsKey(key) && InterfaceCache.expired(file, ttl)) {
                        ThreadPools.loader().execute(() -> {
                            if (ownsLock(key, lock) && InterfaceCache.ttl() > 0) download(key, lock, jarUrl, file, md5Url, true);
                        });
                    }
                } else if (download(key, lock, jarUrl, file, md5Url, remote && ttl > 0)) {
                    load(key, file, lock);
                }
            } else if (jarUrl.startsWith("file")) {
                File local = Path.local(jarUrl);
                String md5 = resolveChecksum(md5Url);
                if (md5Url.isEmpty() || (!md5.isEmpty() && md5.equalsIgnoreCase(Util.md5(local)))) {
                    load(key, local, lock);
                }
            } else {
                String converted = UrlUtil.convert(jarUrl);
                if (ownsLock(key, lock) && !jarUrl.equals(converted)) {
                    parseJar(key, md5Url.isEmpty() ? converted : converted + ";md5;" + md5Url);
                }
            }
        }
    }

    static String sanitizeRemoteMd5(String value) {
        if (value == null) return "";
        String trimmed = value.trim();
        return trimmed.matches("(?i)[0-9a-f]{32}") ? trimmed : "";
    }

    public DexClassLoader dex(String jar) {
        try {
            String key = Util.md5(jar);
            parseJar(key, jar);
            return loaders.get(key);
        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }

    public Spider getSpider(String key, String api, String ext, String jar) {
        String jaKey = Util.md5(jar);
        String spKey = jaKey + key;
        Spider spider = spiders.get(spKey);
        if (spider != null) return spider;
        Object lock = lockFor(spKey);
        synchronized (lock) {
            if (!ownsLock(spKey, lock)) return new SpiderNull();
            spider = spiders.get(spKey);
            if (spider != null) return spider;
            try {
                parseJar(jaKey, jar);
                DexClassLoader loader = loaders.get(jaKey);
                if (loader == null) return new SpiderNull();
                String spiderName = getSpiderName(api);
                if (spiderName.isEmpty()) return new SpiderNull();
                spider = (Spider) loader.loadClass("com.github.catvod.spider." + spiderName).newInstance();
                spider.siteKey = key;
                spider.init(App.get(), ext);
                synchronized (this) {
                    if (!ownsLock(spKey, lock)) {
                        Spider discarded = spider;
                        ThreadPools.loader().execute(discarded::destroy);
                        return new SpiderNull();
                    }
                    spiders.put(spKey, spider);
                }
                return spider;
            } catch (Throwable e) {
                e.printStackTrace();
                return new SpiderNull();
            }
        }
    }

    public Spider getCached(String key) {
        for (Spider spider : spiders.values()) if (spider != null && key.equals(spider.siteKey)) return spider;
        return null;
    }

    private String getSpiderName(String api) {
        int index = api.indexOf("csp_");
        if (index < 0) return "";
        return api.substring(index + 4).trim();
    }

    public JSONObject jsonExt(String jar, String key, LinkedHashMap<String, String> jxs, String url) throws Throwable {
        DexClassLoader loader = dex(jar);
        if (loader == null) throw new IllegalStateException("Missing parser JAR");
        Class<?> clz = loader.loadClass("com.github.catvod.parser.Json" + key);
        Method method = clz.getMethod("parse", LinkedHashMap.class, String.class);
        return (JSONObject) method.invoke(null, jxs, url);
    }

    public JSONObject jsonExtMix(String jar, String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) throws Throwable {
        DexClassLoader loader = dex(jar);
        if (loader == null) throw new IllegalStateException("Missing parser JAR");
        Class<?> clz = loader.loadClass("com.github.catvod.parser.Mix" + key);
        Method method = clz.getMethod("parse", LinkedHashMap.class, String.class, String.class, String.class);
        return (JSONObject) method.invoke(null, jxs, name, flag, url);
    }

    public Object[] proxyInvoke(String key, Map<String, String> params) {
        if (key != null) {
            routed = key;
            return proxyInvoke(JarProxyRoute.resolve(methods, key), params);
        }
        // URLs a spider builds itself (playlist segments, subtitles, posters) carry no key.
        // Try the last routed JAR first, then the others.
        String preferred = routed;
        Object[] result = preferred == null ? null : proxyInvoke(methods.get(preferred), params);
        if (result != null) return result;
        for (Map.Entry<String, Method> entry : methods.entrySet()) {
            if (entry.getKey().equals(preferred)) continue;
            result = proxyInvoke(entry.getValue(), params);
            if (result != null) return result;
        }
        return null;
    }

    private Object[] proxyInvoke(Method method, Map<String, String> params) {
        try {
            return method == null ? null : (Object[]) method.invoke(null, params);
        } catch (Throwable e) {
            e.printStackTrace();
            return null;
        }
    }
}
