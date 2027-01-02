package com.fongmi.android.tv.repository;

import android.net.Uri;
import android.text.TextUtils;

import androidx.collection.ArrayMap;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.config.VodConfig;
import com.fongmi.android.tv.api.loader.JarProxyRoute;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Url;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.player.Source;
import com.fongmi.android.tv.player.extractor.JianPian;
import com.fongmi.android.tv.utils.ResUtil;
import com.fongmi.android.tv.utils.Sniffer;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.net.ExtensionCache;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;
import com.github.catvod.net.OkHttp;
import com.github.catvod.utils.Util;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import okhttp3.Call;
import okhttp3.Response;
import okhttp3.ResponseBody;

public class SpiderRepository {

    private static final SpiderRepository INSTANCE = new SpiderRepository();

    public static SpiderRepository get() {
        return INSTANCE;
    }

    public Result homeContent(String key) throws Exception {
        Site site = TextUtils.isEmpty(key) ? VodConfig.get().getHome() : VodConfig.get().getSite(key);
        if (site.isEmpty()) return Result.empty();
        if (site.getType() == 3) {
            Spider spider = site.recent().spider();
            String homeContent = spider.homeContent(true);
            SpiderDebug.log(homeContent);
            Result result = Result.fromJson(homeContent);
            if (!result.getList().isEmpty()) return absolutePictures(result, site);
            String homeVideoContent = spider.homeVideoContent();
            SpiderDebug.log(homeVideoContent);
            result.setList(Result.fromJson(homeVideoContent).getList());
            return absolutePictures(result, site);
        } else if (site.getType() == 4) {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("filter", "true");
            String homeContent = call(site, params);
            SpiderDebug.log(homeContent);
            return absolutePictures(Result.fromJson(homeContent), site);
        } else {
            String homeContent = call(OkHttp.newCall(site.getApi(), site.getHeaders()));
            SpiderDebug.log(homeContent);
            return fetchPic(site, absolutePictures(Result.fromType(site.getType(), homeContent), site));
        }
    }

    public Result categoryContent(String key, String tid, String page, boolean filter, HashMap<String, String> extend) throws Exception {
        Site site = VodConfig.get().getSite(key);
        if (site.isEmpty()) return Result.empty();
        if (site.getType() == 3) {
            Spider spider = site.recent().spider();
            String categoryContent = spider.categoryContent(tid, page, filter, extend);
            SpiderDebug.log(categoryContent);
            return absolutePictures(Result.fromJson(categoryContent), site);
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            if (site.getType() == 1 && !extend.isEmpty()) params.put("f", App.gson().toJson(extend));
            if (site.getType() == 4) params.put("ext", Util.base64(App.gson().toJson(extend), Util.URL_SAFE));
            params.put("ac", site.getType() == 0 ? "videolist" : "detail");
            params.put("t", tid);
            params.put("pg", page);
            String categoryContent = call(site, params);
            SpiderDebug.log(categoryContent);
            return absolutePictures(Result.fromType(site.getType(), categoryContent), site);
        }
    }

    public Result detailContent(String key, String id) throws Exception {
        return detailContent(VodConfig.get().getSite(key), key, id, true);
    }

    public Result standbyDetail(Site site, String id) throws Exception {
        return detailContent(site, site.getKey(), id, false);
    }

    private Result detailContent(Site site, String key, String id, boolean selected) throws Exception {
        return prepareDetailResult(absolutePictures(requestDetail(site, key, id, selected), site));
    }

    /** Artwork does not need playback source extraction or a change of active spider. */
    public String historyPoster(Site site, String id, String title) throws Exception {
        return findPoster(absolutePictures(requestDetail(site, site.getKey(), id, false), site).getList(), id, title);
    }

    static String findPoster(List<Vod> items, String id, String title) {
        for (Vod item : items) {
            if (!id.isEmpty() && id.equals(item.getVodId())) return item.getVodPic();
        }
        if (items.size() == 1 && items.get(0).getVodId().isEmpty() && !title.isEmpty()
                && title.equals(items.get(0).getVodName())) return items.get(0).getVodPic();
        return "";
    }

    private Result requestDetail(Site site, String key, String id, boolean selected) throws Exception {
        if (site.getType() == 3) {
            Spider spider = (selected ? site.recent() : site).spider();
            String detailContent = spider.detailContent(java.util.Collections.singletonList(id));
            SpiderDebug.log(detailContent);
            return Result.fromJson(detailContent);
        } else if (site.isEmpty() && "push_agent".equals(key)) {
            return Result.vod(createPushVod(id));
        } else if (site.isEmpty()) {
            return Result.empty();
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("ac", site.getType() == 0 ? "videolist" : "detail");
            params.put("ids", id);
            String detailContent = call(site, params);
            SpiderDebug.log(detailContent);
            return Result.fromType(site.getType(), detailContent);
        }
    }

    public Result action(String key, String action) throws Exception {
        Site site = VodConfig.get().getSite(key);
        if (site.isEmpty()) return Result.empty();
        switch (site.getType()) {
            case 3:
                return Result.fromJson(site.recent().spider().action(action));
            case 4:
                return Result.fromJson(call(OkHttp.newCall(action, site.getHeaders())));
            default:
                return Result.empty();
        }
    }

    public Result playerContent(String key, String flag, String id) throws Exception {
        return playerContent(key, flag, id, false, result -> {});
    }

    public Result downloadContent(String key, String flag, String id) throws Exception {
        return playerContent(key, flag, id, true, result -> {});
    }

    public Result playerContent(String key, String flag, String id, boolean download, java.util.function.Consumer<Result> select) throws Exception {
        Site site = VodConfig.get().getSite(key);
        if (site.getType() == 3 || site.getType() == 4) {
            if (site.getType() == 3) site.recent();
            return preparePlayerResult(key, flag, site, requestPlayer(site, flag, id), download, select);
        } else if (site.isEmpty() && "push_agent".equals(key)) {
            Result result = new Result();
            result.setParse(0);
            result.setFlag(flag);
            result.setUrl(Url.create().add(UrlUtil.normalize(id, "")));
            result.setUrl(UrlUtil.normalize((download ? Source.get().fetchForDownload(result) : Source.get().fetch(result)), ""));
            return result;
        } else if (site.isEmpty()) {
            return Result.empty();
        } else {
            Result result = new Result();
            Url url = Url.create().add(UrlUtil.normalize(id, site.getApi()));
            boolean jianPian = JianPian.supports(UrlUtil.scheme(id));
            String type = jianPian ? null : Uri.parse(id).getQueryParameter("type");
            if ("json".equals(type)) {
                result = Result.fromJson(call(OkHttp.newCall(id, site.getHeaders())));
                url = result.getUrl().normalize(site.getApi());
            }
            result.setUrl(url);
            select.accept(result);
            if (result.getFlag().isEmpty()) result.setFlag(flag);
            result.applyHeaderDefaults(site.getHeader());
            if (result.getPlayUrl().isEmpty()) result.setPlayUrl(site.getPlayUrl());
            result.setKey(key);
            result.setUrl(UrlUtil.normalize((download ? Source.get().fetchForDownload(result) : Source.get().fetch(result)), site.getApi()));
            if (!jianPian && !"json".equals(type)) result.setParse(Sniffer.isVideoFormat(url.v()) && result.getPlayUrl().isEmpty() ? 0 : 1);
            SpiderDebug.log(result.toString());
            return result;
        }
    }

    private String requestPlayer(Site site, String flag, String id) throws Exception {
        if (site.getType() == 3) return site.spider().playerContent(flag, id, VodConfig.get().getFlags());
        ArrayMap<String, String> params = new ArrayMap<>();
        params.put("play", id);
        params.put("flag", flag);
        return call(site, params);
    }

    /** Fetch spider output only. Source.fetch owns global playback services and must wait for selection. */
    public interface PreparedPlayer {
        default Result preview() { return null; }
        Result resolve(java.util.function.Consumer<Result> select) throws Exception;
    }

    public PreparedPlayer standbyPlayer(Site site, String flag, String id) throws Exception {
        if (site.getType() != 3 && site.getType() != 4) return null;
        String content = requestPlayer(site, flag, id);
        Result result = Result.fromJson(content);
        if (result.hasErrorMsg() || result.isRequestFailed() || result.getUrl().v().isEmpty()) return null;
        return new PreparedPlayer() {
            @Override public Result preview() { return result; }
            @Override public Result resolve(java.util.function.Consumer<Result> select) throws Exception {
                return preparePlayerResult(site.getKey(), flag, site.getType() == 3 ? site.recent() : site, content, false, select);
            }
        };
    }

    private Result preparePlayerResult(String key, String flag, Site site, String content, boolean download, java.util.function.Consumer<Result> select) throws Exception {
        SpiderDebug.log(content);
        Result result = Result.fromJson(content);
        if (result.getFlag().isEmpty()) result.setFlag(flag);
        result.applyHeaderDefaults(site.getHeader());
        result.getUrl().normalize(site.getApi());
        if (site.getApi().startsWith("csp_")) {
            result.getUrl().getValues().forEach(value -> value.setV(JarProxyRoute.bind(value.getV(), site.getJar())));
            result.setPlayUrl(JarProxyRoute.bind(result.getPlayUrl(), site.getJar()));
        }
        select.accept(result);
        result.setUrl(UrlUtil.normalize((download ? Source.get().fetchForDownload(result) : Source.get().fetch(result)), site.getApi()));
        result.setKey(key);
        return result;
    }

    public Result searchContent(Site site, String keyword, boolean quick) throws Exception {
        return searchContent(site, keyword, quick, "1");
    }

    public Result searchContent(Site site, String keyword, boolean quick, String page) throws Exception {
        return searchContent(site, keyword, quick, page, null);
    }

    public Result searchContent(Site site, String keyword, boolean quick, String page, java.util.function.Consumer<Call> callTracker) throws Exception {
        Result result = searchTitles(site, keyword, quick, page, callTracker);
        return !quick && site.getType() <= 2 ? fetchPic(site, result) : result;
    }

    public Result searchTitles(Site site, String keyword, boolean quick, String page, java.util.function.Consumer<Call> callTracker) throws Exception {
        if (site.getType() == 3) {
            Spider spider = site.recent().spider();
            String searchContent = spider.searchContent(keyword, quick, page);
            SpiderDebug.log(site.getName() + "," + searchContent);
            return attachSite(Result.fromJson(searchContent), site);
        } else {
            ArrayMap<String, String> params = new ArrayMap<>();
            params.put("wd", keyword);
            params.put("pg", page);
            params.put("quick", String.valueOf(quick));
            String searchContent = call(site, params, callTracker);
            SpiderDebug.log(site.getName() + "," + searchContent);
            Result result = Result.fromType(site.getType(), searchContent);
            if (!quick && site.getType() <= 2) filterCategories(site, result);
            return attachSite(result, site);
        }
    }

    private Vod createPushVod(String id) {
        Vod vod = new Vod();
        vod.setVodId(id);
        vod.setVodName(id);
        vod.setVodPic(ResUtil.getString(R.string.push_image));
        vod.setVodFlags(Flag.create(ResUtil.getString(R.string.push), ResUtil.getString(R.string.play), id));
        return vod;
    }

    interface EpisodeParser {
        void parse(java.util.List<Flag> flags) throws Exception;
    }

    private Result prepareDetailResult(Result result) throws Exception {
        return prepareDetailResult(result, flags -> Source.get().parse(flags));
    }

    static Result prepareDetailResult(Result result, EpisodeParser parser) throws Exception {
        if (!result.getList().isEmpty()) {
            Vod vod = result.getList().get(0);
            vod.setVodFlags();
            parser.parse(vod.getVodFlags());
        }
        return result;
    }

    private Result attachSite(Result result, Site site) {
        for (Vod vod : result.getList()) vod.setSite(site);
        return absolutePictures(result, site);
    }

    /**
     * Resolve relative artwork while the owning site is known. Home and category items carry no
     * site, and favorites, history and playback artwork keep only the address.
     */
    private static Result absolutePictures(Result result, Site site) {
        String api = site.getApi();
        if (!api.startsWith("http")) return result;
        for (Vod vod : result.getList()) {
            String picture = vod.getVodPic();
            if (!picture.isEmpty() && UrlUtil.scheme(picture).isEmpty()) vod.setVodPic(UrlUtil.normalize(picture, api));
        }
        return result;
    }

    private String call(Site site, ArrayMap<String, String> params) throws IOException {
        return call(site, params, null);
    }

    private String call(Call call) throws IOException {
        return call(call, null);
    }

    private String call(Call call, java.util.function.Consumer<Call> callTracker) throws IOException {
        throwIfInterrupted();
        if (callTracker != null) callTracker.accept(call);
        try (Response res = call.execute()) {
            if (!res.isSuccessful()) throw new IOException(res.code() + " " + res.message());
            ResponseBody body = res.body();
            return body == null ? "" : body.string();
        } finally {
            if (callTracker != null) callTracker.accept(call);
        }
    }

    private void throwIfInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Request cancelled");
    }

    private String call(Site site, ArrayMap<String, String> params, java.util.function.Consumer<Call> callTracker) throws IOException {
        String endpoint = site.getExt();
        String extend = endpoint;
        if (endpoint.startsWith("http")) {
            ExtensionCache.register(endpoint);
            Call extCall = OkHttp.newCall(endpoint, site.getHeaders());
            try {
                extend = call(extCall, callTracker);
            } catch (IOException error) {
                if (extCall.isCanceled() || Thread.currentThread().isInterrupted()) throw error;
                extend = "";
            }
        }
        if (!extend.isEmpty()) params.put("extend", extend);

        Call call = params.toString().length() <= 1000 ? OkHttp.newCall(site.getApi(), site.getHeaders(), params) : OkHttp.newCall(site.getApi(), site.getHeaders(), OkHttp.toBody(params));
        return call(call, callTracker);
    }

    private static void filterCategories(Site site, Result result) {
        if (site.getCategories().isEmpty()) return;
        List<Vod> listed = new ArrayList<>();
        for (Vod item : result.getList()) {
            if (site.getCategories().contains(item.getTypeName())) listed.add(item);
        }
        result.setList(listed);
    }

    public static List<String> missingPictures(List<Vod> items) {
        List<String> ids = new ArrayList<>();
        for (Vod item : items) {
            if (item.getVodPic().isEmpty() && !item.getVodId().isEmpty()) ids.add(item.getVodId());
        }
        return ids;
    }

    public List<Vod> pictures(Site site, List<String> ids) throws IOException {
        ArrayMap<String, String> params = new ArrayMap<>();
        params.put("ac", site.getType() == 0 ? "videolist" : "detail");
        params.put("ids", TextUtils.join(",", ids));
        Call request = OkHttp.newCall(site.getApi(), site.getHeaders(), params);
        return absolutePictures(Result.fromType(site.getType(), call(request)), site).getList();
    }

    private Result fetchPic(Site site, Result result) throws Exception {
        if (site.getType() > 2 || result.getList().isEmpty()) return result;
        filterCategories(site, result);
        List<String> ids = missingPictures(result.getList());
        if (ids.isEmpty()) return result;
        try {
            applyPictures(result, result.getList(), pictures(site, ids));
        } catch (IOException error) {
            com.github.catvod.net.HttpCallScope.throwIfCancelled();
        }
        return result;
    }

    static void applyPictures(Result result, List<Vod> listed, List<Vod> details) {
        mergePictures(listed, details);
        result.setList(listed);
    }

    public static java.util.Set<Vod> mergePictures(List<Vod> listed, List<Vod> details) {
        java.util.Set<Vod> changed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        HashMap<String, String> pictures = new HashMap<>();
        for (Vod item : details) {
            if (!item.getVodId().isEmpty() && !item.getVodPic().isEmpty()) {
                pictures.putIfAbsent(item.getVodId(), item.getVodPic());
            }
        }
        for (Vod item : listed) {
            String picture = pictures.get(item.getVodId());
            if (picture != null && item.getVodPic().isEmpty()) {
                item.setVodPic(picture);
                changed.add(item);
            }
        }
        return changed;
    }
}
