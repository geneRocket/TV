package com.fongmi.android.tv.player;

import android.text.TextUtils;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.api.loader.JarProxyRoute;
import com.fongmi.android.tv.bean.Parse;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.impl.ParseCallback;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.ui.custom.CustomWebView;
import com.fongmi.android.tv.utils.ThreadPools;
import com.fongmi.android.tv.utils.UrlUtil;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Json;
import com.google.common.net.HttpHeaders;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.Call;

public class ParseJob implements ParseCallback {

    private final List<CustomWebView> webViews;
    private final CopyOnWriteArrayList<Future<?>> parseTasks;
    private ExecutorService executor;
    private ExecutorService infinite;
    private Future<?> task;
    private final Set<Call> activeCalls;
    private volatile boolean callsCancelled;
    private volatile Runnable timeout;
    private volatile Runnable delivery;
    private ParseCallback callback;
    private Parse parse;
    private String parserJar;
    private List<Parse> parserEntries;
    private volatile boolean stopped;
    private final AtomicBoolean completed;

    public static ParseJob create(ParseCallback callback) {
        return new ParseJob(callback);
    }

    public ParseJob(ParseCallback callback) {
        this.executor = ThreadPools.newSingle("parse-job");
        this.infinite = ThreadPools.parse();
        this.webViews = new ArrayList<>();
        this.parseTasks = new CopyOnWriteArrayList<>();
        this.activeCalls = ConcurrentHashMap.newKeySet();
        this.callback = callback;
        this.completed = new AtomicBoolean(false);
    }

    public ParseJob start(Result result, boolean useParse) {
        stopped = false;
        callsCancelled = false;
        completed.set(false);
        setParse(result, useParse);
        execute(result);
        return this;
    }

    private void setParse(Result result, boolean useParse) {
        VodConfig config = VodConfig.get();
        if (useParse) parse = config.getParse();
        if (result.getPlayUrl().startsWith("json:")) parse = Parse.get(1, result.getPlayUrl().substring(5));
        if (result.getPlayUrl().startsWith("parse:")) parse = config.getParse(result.getPlayUrl().substring(6), result.getKey());
        if (parse == null || parse.isEmpty()) parse = Parse.get(0, result.getPlayUrl());
        else parse = parse.copy();
        if (parse.getType() == 2 || parse.getType() == 3) {
            parserJar = parse.sourceJar();
            if (parserJar.isEmpty() && parse.sourceId() == VodConfig.siteCid(result.getKey(), config.getConfig().getId())) {
                parserJar = config.getSite(result.getKey()).getJar();
            }
            parserEntries = config.getParses();
        }
        parse.getExt().setHeader(App.gson().toJsonTree(mergeHeaders(parse.getHeaders(), result.getHeaders())));
        parse.setClick(getClick(result));
    }

    private String getClick(Result result) {
        String click = VodConfig.get().getSite(result.getKey()).getClick();
        if (!TextUtils.isEmpty(click)) return click;
        return result.getClick();
    }

    private void execute(Result result) {
        clearTimeout();
        timeout = () -> {
            if (task != null) task.cancel(true);
            cancelActiveCalls();
            onParseError();
        };
        long timeoutMs = parse != null && (parse.getType() == 0 || parse.getType() == 4)
                ? Constant.TIMEOUT_PARSE_WEB : Constant.TIMEOUT_PARSE_DEF;
        try {
            task = executor.submit(getTask(result));
            App.post(timeout, timeoutMs);
        } catch (Throwable e) {
            onParseError();
        }
    }

    private Runnable getTask(Result result) {
        return () -> {
            try {
                doInBackground(result.getKey(), UrlUtil.stripTag(result.getUrl().v()), result.getFlag());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Throwable e) {
                onParseError();
            }
        };
    }

    private void doInBackground(String key, String webUrl, String flag) throws Throwable {
        switch (parse.getType()) {
            case 0: //嗅探
                startWeb(key, parse, webUrl);
                break;
            case 1: //Json
                jsonParse(parse, webUrl, true);
                break;
            case 2: //Json擴展
                jsonExtend(webUrl);
                break;
            case 3: //Json聚合
                jsonMix(webUrl, flag);
                break;
            case 4: //超級解析
                godParse(webUrl, flag);
                break;
            default:
                onParseError();
                break;
        }
    }

    private void jsonParse(Parse item, String webUrl, boolean error) throws Exception {
        String body = requestString(item.getUrl() + webUrl, item.getHeaders());
        if (TextUtils.isEmpty(body)) {
            if (error) onParseError();
            return;
        }
        JsonObject object = Json.parse(body).getAsJsonObject();
        String url = Json.safeString(object, "url");
        JsonObject data = object.getAsJsonObject("data");
        if (url.isEmpty()) url = Json.safeString(data, "url");
        checkResult(responseHeaders(object, parse.getHeaders()), url, item.getName(), error);
    }

    private String requestString(String url, Map<String, String> headers) throws Exception {
        Call call = OkHttp.client(Constant.TIMEOUT_PARSE_DEF).newCall(new okhttp3.Request.Builder().url(url).headers(okhttp3.Headers.of(headers)).build());
        synchronized (activeCalls) {
            activeCalls.add(call);
            if (callsCancelled) {
                call.cancel();
                activeCalls.remove(call);
                throw new IOException("Parse request cancelled");
            }
        }
        try (Response response = call.execute()) {
            if (!response.isSuccessful()) throw new IOException(response.code() + " " + response.message());
            ResponseBody body = response.body();
            return body == null ? "" : body.string();
        } finally {
            activeCalls.remove(call);
        }
    }

    private void jsonExtend(String webUrl) throws Throwable {
        LinkedHashMap<String, String> jxs = new LinkedHashMap<>();
        for (Parse item : parserEntries) {
            if (item.sourceId() == parse.sourceId() && item.getType() == 1) jxs.putIfAbsent(item.originalName(), item.extUrl());
        }
        checkResult(Result.fromObject(BaseLoader.get().jsonExt(parserJar, parse.getUrl(), jxs, webUrl)));
    }

    private void jsonMix(String webUrl, String flag) throws Throwable {
        LinkedHashMap<String, HashMap<String, String>> jxs = new LinkedHashMap<>();
        for (Parse item : parserEntries) {
            if (item.sourceId() != parse.sourceId()) continue;
            if (item.selectionKey().equals(parse.selectionKey())) jxs.put(item.originalName(), item.mixMap());
            else jxs.putIfAbsent(item.originalName(), item.mixMap());
        }
        checkResult(Result.fromObject(BaseLoader.get().jsonExtMix(parserJar, flag, parse.getUrl(), parse.originalName(), jxs, webUrl)));
    }

    private void godParse(String webUrl, String flag) throws Exception {
        List<Parse> json = VodConfig.get().getParses(1, flag);
        List<Parse> webs = VodConfig.get().getParses(0, flag);
        if (json.isEmpty()) {
            if (!webs.isEmpty()) startWeb(webs, webUrl);
            else onParseError();
            return;
        }
        CountDownLatch latch = new CountDownLatch(json.size());
        for (Parse item : json) parseTasks.add(infinite.submit(() -> jsonParse(latch, item, webUrl)));
        if (!webs.isEmpty()) {
            startWeb(webs, webUrl);
            return;
        }
        latch.await();
        onParseError();
    }

    private void jsonParse(CountDownLatch latch, Parse item, String webUrl) {
        try {
            jsonParse(item, webUrl, false);
        } catch (Exception e) {
            ThreadPools.log(e, "Parallel parse failed.");
        } finally {
            latch.countDown();
        }
    }

    private void checkResult(Map<String, String> headers, String url, String from, boolean error) {
        if (!TextUtils.isEmpty(url)) {
            onParseSuccess(headers, url, from);
        } else if (error) {
            onParseError();
        }
    }

    private void checkResult(Result result) {
        result.setUrl(JarProxyRoute.bind(result.getUrl().v(), parserJar));
        result.setHeader(App.gson().toJsonTree(mergeHeaders(parse.getHeaders(), result.getHeaders())));
        if (result.getUrl().isEmpty()) onParseError();
        else if (result.getParse() == 1) {
            extendWebTimeout();
            startWeb(result.getHeaders(), UrlUtil.convert(result.getUrl().v()));
        } else onParseSuccess(result.getHeaders(), result.getUrl().v(), result.getJxFrom());
    }

    private void extendWebTimeout() {
        if (stopped || completed.get()) return;
        clearTimeout();
        timeout = () -> {
            if (task != null) task.cancel(true);
            cancelActiveCalls();
            onParseError();
        };
        App.post(timeout, Constant.TIMEOUT_PARSE_WEB);
    }

    private void startWeb(List<Parse> items, String webUrl) {
        StringBuilder sb = new StringBuilder();
        for (Parse item : items) sb.append(item.getUrl()).append(";");
        String jxs = encode(Util.substring(sb.toString()));
        String url = encode(webUrl);
        startWeb(new HashMap<>(), Server.get().getAddress("/parse?jxs=" + jxs + "&url=" + url));
    }

    private String encode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            ThreadPools.log(e, "Parse url encode failed.");
            return "";
        }
    }

    private void startWeb(String key, Parse item, String webUrl) {
        startWeb(key, item.getName(), item.getHeaders(), item.getUrl() + webUrl, item.getClick());
    }

    private void startWeb(Map<String, String> headers, String url) {
        startWeb("", "", headers, url, "");
    }

    private void startWeb(String key, String from, Map<String, String> headers, String url, String click) {
        App.post(() -> {
            if (stopped) return;
            webViews.add(CustomWebView.create(App.get()).start(key, from, headers, url, click, this, !url.contains("player/?url=")));
        });
    }

    static Map<String, String> responseHeaders(JsonObject object, Map<String, String> configured) {
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        putHeaders(headers, configured);
        if (object.has("header") && object.get("header").isJsonObject()) putHeaders(headers, Json.toMap(object.get("header")));
        JsonObject data = object.has("data") && object.get("data").isJsonObject() ? object.getAsJsonObject("data") : null;
        if (data != null && data.has("header") && data.get("header").isJsonObject()) putHeaders(headers, Json.toMap(data.get("header")));
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) if (!entry.getValue().isJsonNull() && (entry.getKey().equalsIgnoreCase(HttpHeaders.USER_AGENT) || entry.getKey().equalsIgnoreCase(HttpHeaders.REFERER) || entry.getKey().equalsIgnoreCase("ua"))) headers.put(UrlUtil.fixHeader(entry.getKey()), entry.getValue().getAsString());
        return headers;
    }

    private static void putHeaders(Map<String, String> target, Map<String, String> source) {
        for (Map.Entry<String, String> entry : source.entrySet()) target.put(UrlUtil.fixHeader(entry.getKey()), entry.getValue());
    }

    static Map<String, String> mergeHeaders(Map<String, String> configured, Map<String, String> source) {
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, String> entry : configured.entrySet()) headers.put(UrlUtil.fixHeader(entry.getKey()), entry.getValue());
        for (Map.Entry<String, String> entry : source.entrySet()) headers.put(UrlUtil.fixHeader(entry.getKey()), entry.getValue());
        return headers;
    }

    @Override
    public void onParseSuccess(Map<String, String> headers, String url, String from) {
        if (!completed.compareAndSet(false, true)) return;
        clearTimeout();
        delivery = () -> {
            if (stopped) return;
            if (callback != null) callback.onParseSuccess(headers, url, from);
            stop();
        };
        App.post(delivery);
    }

    @Override
    public void onParseError() {
        if (!completed.compareAndSet(false, true)) return;
        clearTimeout();
        delivery = () -> {
            if (stopped) return;
            if (callback != null) callback.onParseError();
            stop();
        };
        App.post(delivery);
    }

    private void clearTimeout() {
        if (timeout == null) return;
        App.removeCallbacks(timeout);
        timeout = null;
    }

    private void stopWeb() {
        for (CustomWebView webView : webViews) webView.stop(false);
        webViews.clear();
    }

    private void cancelActiveCalls() {
        synchronized (activeCalls) {
            callsCancelled = true;
            for (Call call : activeCalls) call.cancel();
            activeCalls.clear();
        }
    }

    public void stop() {
        if (stopped && executor == null && infinite == null) return;
        stopped = true;
        completed.set(true);
        clearTimeout();
        if (delivery != null) App.removeCallbacks(delivery);
        delivery = null;
        if (task != null) task.cancel(true);
        cancelActiveCalls();
        ExecutorService currentExecutor = executor;
        ExecutorService currentInfinite = infinite;
        ThreadPools.shutdown(currentExecutor);
        for (Future<?> task : parseTasks) ThreadPools.cancel(currentInfinite, task);
        parseTasks.clear();
        infinite = null;
        this.task = null;
        executor = null;
        timeout = null;
        callback = null;
        stopWeb();
    }
}
