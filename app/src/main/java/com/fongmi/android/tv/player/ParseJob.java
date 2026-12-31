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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.HttpUrl;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.Call;

public class ParseJob implements ParseCallback {

    private final List<CustomWebView> webViews;
    // Each job owns its candidates, never the shared executor.
    static final class Candidates implements AutoCloseable {
        private final ExecutorService pool;
        private final List<Future<?>> tasks = new ArrayList<>();
        private boolean closed;

        Candidates(ExecutorService pool) { this.pool = pool; }

        synchronized boolean submit(Runnable work) {
            if (closed) return false;
            tasks.add(pool.submit(work));
            return true;
        }

        @Override public synchronized void close() {
            closed = true;
            for (Future<?> task : tasks) ThreadPools.cancel(pool, task);
            tasks.clear();
        }
    }

    private final Candidates candidates = new Candidates(ThreadPools.parse());
    private ExecutorService executor;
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
        this.webViews = new ArrayList<>();
        this.activeCalls = ConcurrentHashMap.newKeySet();
        this.callback = callback;
        this.completed = new AtomicBoolean(false);
    }

    public ParseJob start(Result result, boolean useParse) {
        stopped = false;
        callsCancelled = false;
        completed.set(false);
        setParse(result, useParse);
        if (parse == null) onParseError();
        else execute(result);
        return this;
    }

    private void setParse(Result result, boolean useParse) {
        VodConfig config = VodConfig.get();
        if (useParse) parse = config.getParse();
        if (result.getPlayUrl().startsWith("json:")) parse = Parse.get(1, result.getPlayUrl().substring(5));
        if (result.getPlayUrl().startsWith("parse:")) {
            parse = config.getParse(result.getPlayUrl().substring(6), result.getKey());
            // An unavailable named parser is not a WebView URL.
            if (parse == null) return;
        }
        if (parse == null || parse.isEmpty()) parse = Parse.get(0, result.getPlayUrl());
        else parse = parse.copy();
        if (parse.getType() == 2 || parse.getType() == 3) {
            parserJar = parse.sourceJar();
            if (parserJar.isEmpty() && parse.sourceId() == VodConfig.siteCid(result.getKey(), config.getConfig().getId())) {
                parserJar = config.getSite(result.getKey()).getJar();
            }
            parserEntries = config.getParses();
        } else if (parse.getType() == 4) {
            parserEntries = config.automaticParses(result.getKey());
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
        Map<String, String> common = item == parse ? null : parse.getHeaders();
        Map<String, String> candidate = common == null ? item.getHeaders() : parallelRequestHeaders(common, item.getHeaders());
        String body = requestString(item.getUrl() + webUrl, candidate);
        if (TextUtils.isEmpty(body)) {
            if (error) onParseError();
            return;
        }
        JsonObject object = Json.parse(body).getAsJsonObject();
        String url = Json.safeString(object, "url");
        if (url.isEmpty()) url = Json.safeString(Json.safeObject(object.get("data")), "url");
        Map<String, String> defaults = candidateHeaders(common, candidate, item.getUrl(), url);
        checkResult(responseHeaders(object, defaults), url, item.getName(), error);
    }

    private String requestString(String url, Map<String, String> headers) throws Exception {
        Call call = OkHttp.client(Constant.TIMEOUT_PARSE_DEF).newCall(new okhttp3.Request.Builder().url(url).headers(PlaybackHeaders.toHeaders(headers)).build());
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
        List<Parse> json = VodConfig.matchingParses(parserEntries, 1, flag);
        List<Parse> webs = VodConfig.matchingParses(parserEntries, 0, flag);
        if (json.isEmpty()) {
            if (!webs.isEmpty()) startWeb(webs, webUrl);
            else onParseError();
            return;
        }
        CountDownLatch latch = new CountDownLatch(json.size());
        for (Parse item : json) {
            if (completed.get() || !candidates.submit(() -> jsonParse(latch, item, webUrl))) return;
        }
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
        Map<String, String> headers = mergeHeaders(parse.getHeaders(), result.getHeaders());
        if (result.getUrl().isEmpty()) onParseError();
        else if (result.getParse() == 1) {
            extendWebTimeout();
            startWeb(headers, UrlUtil.convert(result.getUrl().v()));
        } else onParseSuccess(headers, result.getUrl().v(), result.getJxFrom());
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
        // A shared iframe page cannot attach different request headers to each parser.
        for (Parse item : items) {
            Map<String, String> headers = parallelRequestHeaders(parse.getHeaders(), item.getHeaders());
            if (headers.isEmpty() && TextUtils.isEmpty(item.getClick())) sb.append(item.getUrl()).append(";");
            else startWeb("", item.getName(), headers, item.getUrl() + webUrl, item.getClick());
        }
        if (sb.length() == 0) return;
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
            if (stopped || completed.get()) return;
            boolean parallel = parse.getType() == 4;
            ParseCallback scoped = new ParseCallback() {
                @Override public void onParseSuccess(Map<String, String> detected, String mediaUrl, String source) {
                    Map<String, String> common = parallel ? parse.getHeaders() : null;
                    Map<String, String> defaults = candidateHeaders(common, headers, url, mediaUrl);
                    ParseJob.this.onParseSuccess(mergeHeaders(defaults, detected), mediaUrl, source);
                }

                @Override public void onParseError() {
                    // Other candidates may still succeed before the job's shared timeout.
                    if (!parallel) ParseJob.this.onParseError();
                }
            };
            webViews.add(CustomWebView.create(App.get()).start(key, from, headers, url, click, scoped, !url.contains("player/?url=")));
        });
    }

    static Map<String, String> parallelRequestHeaders(Map<String, String> common, Map<String, String> candidate) {
        // Only share browser defaults with competing endpoints, never cookies or private tokens.
        Map<String, String> browser = new HashMap<>();
        for (Map.Entry<String, String> entry : common.entrySet()) {
            String name = entry.getKey();
            if (HttpHeaders.USER_AGENT.equalsIgnoreCase(name) || HttpHeaders.REFERER.equalsIgnoreCase(name)
                    || HttpHeaders.ORIGIN.equalsIgnoreCase(name)) browser.put(name, entry.getValue());
        }
        return mergeHeaders(browser, candidate);
    }

    static Map<String, String> candidateHeaders(Map<String, String> common, Map<String, String> candidate,
                                                String parserUrl, String mediaUrl) {
        Map<String, String> defaults = mergeHeaders(common, candidate);
        // Credentials used to access the parser are not credentials for another origin.
        // Explicit media response headers are applied after this step.
        HttpUrl parser = HttpUrl.parse(parserUrl);
        HttpUrl media = HttpUrl.parse(mediaUrl);
        if (parser == null || media == null || !parser.scheme().equals(media.scheme())
                || !parser.host().equals(media.host()) || parser.port() != media.port()) {
            defaults.remove(HttpHeaders.AUTHORIZATION);
            defaults.remove(HttpHeaders.COOKIE);
            defaults.remove(HttpHeaders.PROXY_AUTHORIZATION);
        }
        return defaults;
    }

    static Map<String, String> responseHeaders(JsonObject object, Map<String, String> configured) {
        Map<String, String> headers = mergeHeaders(configured, Json.toMap(object.get("header")));
        JsonObject data = Json.safeObject(object.get("data"));
        PlaybackHeaders.putHeaders(headers, Json.toMap(data.get("header")));
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            if (!entry.getValue().isJsonPrimitive()) continue;
            String name = entry.getKey();
            if ("ua".equalsIgnoreCase(name)) name = HttpHeaders.USER_AGENT;
            if (HttpHeaders.USER_AGENT.equalsIgnoreCase(name) || HttpHeaders.REFERER.equalsIgnoreCase(name)) {
                headers.put(UrlUtil.fixHeader(name), entry.getValue().getAsString());
            }
        }
        return headers;
    }

    static Map<String, String> mergeHeaders(Map<String, String> configured, Map<String, String> source) {
        return PlaybackHeaders.merge(configured, source);
    }

    @Override
    public void onParseSuccess(Map<String, String> headers, String url, String from) {
        if (!completed.compareAndSet(false, true)) return;
        clearTimeout();
        delivery = () -> deliver(target -> target.onParseSuccess(headers, url, from));
        App.post(delivery);
    }

    @Override
    public void onParseError() {
        if (!completed.compareAndSet(false, true)) return;
        clearTimeout();
        delivery = () -> deliver(ParseCallback::onParseError);
        App.post(delivery);
    }

    void deliver(java.util.function.Consumer<ParseCallback> action) {
        ParseCallback target = callback;
        if (stopped) return;
        try {
            if (target != null) action.accept(target);
        } finally {
            stop();
        }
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
        if (stopped && executor == null) return;
        stopped = true;
        completed.set(true);
        clearTimeout();
        if (delivery != null) App.removeCallbacks(delivery);
        delivery = null;
        if (task != null) task.cancel(true);
        cancelActiveCalls();
        ExecutorService currentExecutor = executor;
        ThreadPools.shutdown(currentExecutor);
        candidates.close();
        this.task = null;
        executor = null;
        timeout = null;
        callback = null;
        stopWeb();
    }
}
