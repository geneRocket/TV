package com.fongmi.android.tv.model;

import android.net.Uri;
import android.text.TextUtils;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Constant;
import com.fongmi.android.tv.R;
import com.fongmi.android.tv.api.EpgParser;
import com.fongmi.android.tv.api.EpgDay;
import com.fongmi.android.tv.api.LiveParser;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.bean.Channel;
import com.fongmi.android.tv.bean.Catchup;
import com.fongmi.android.tv.bean.Epg;
import com.fongmi.android.tv.bean.EpgData;
import com.fongmi.android.tv.bean.Group;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.player.Source;
import com.fongmi.android.tv.player.live.LiveFallback;
import com.fongmi.android.tv.player.extractor.JianPian;
import com.fongmi.android.tv.utils.AppTaskScheduler;
import com.fongmi.android.tv.utils.ThreadPools;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.net.OkHttp;
import com.github.catvod.net.HttpCallScope;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import com.fongmi.android.tv.utils.TaskScope;

import okhttp3.Call;
import okhttp3.Headers;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

public class LiveViewModel extends ViewModel {

    private final TimeZone defaultTimeZone;
    private volatile TimeZone sourceTimeZone;

    private final MutableLiveData<Channel> url;
    private final MutableLiveData<Boolean> xml;
    private final MutableLiveData<Live> live;
    private final MutableLiveData<Epg> epg;

    private final List<String> fallbackTasks = new ArrayList<>();
    private final TaskScope tasks;
    private final TaskScope urlTasks;
    private final ExecutorService executor;
    private final ExecutorService urlExecutor;

    public LiveViewModel() {
        this.defaultTimeZone = TimeZone.getDefault();
        this.live = new MutableLiveData<>();
        this.epg = new MutableLiveData<>();
        this.url = new MutableLiveData<>();
        this.xml = new MutableLiveData<>();
        this.executor = ThreadPools.newFixed("live", 3);
        this.urlExecutor = ThreadPools.newSingle("live-url");
        this.tasks = new TaskScope(executor, AppTaskScheduler.get(), error -> ThreadPools.log(error, "Live request failed."), false);
        this.urlTasks = new TaskScope(urlExecutor, AppTaskScheduler.get(), error -> ThreadPools.log(error, "Live URL request failed."), false);
    }

    public void getLive(Live item) {
        getLive(item, false);
    }

    public void getLive(Live item, boolean refresh) {
        Live draft = item.playlistCopy(refresh && (!item.getUrl().isEmpty() || item.getType() == 3));
        submitLive(item, () -> {
            LiveParser.start(draft);
            verify(draft);
            for (Group group : draft.getGroups()) {
                if (group.isKeep()) continue;
                for (Channel channel : group.getChannel()) {
                    for (String url : channel.getUrls()) if (url != null && !url.trim().isEmpty()) return draft;
                }
            }
            throw new IOException("Empty live playlist");
        });
    }

    public LiveData<Channel> url() {
        return url;
    }

    public LiveData<Boolean> xml() {
        return xml;
    }

    public LiveData<Live> live() {
        return live;
    }

    public LiveData<Epg> epg() {
        return epg;
    }

    public void getXml(Live item) {
        if (item.getGroups().isEmpty()) return;
        submitXml(() -> EpgParser.start(item));
    }

    public void getEpg(Channel item) {
        TimeZone timeZone = epgTimeZone(item);
        String date = createDateFormat(timeZone).format(new Date());
        String epg = item.getEpg().replace("{date}", date);
        String url = epg.startsWith("file") ? epg : UrlUtil.normalize(epg, "");
        Live source = live.getValue();
        submitEpg(() -> {
            if (!url.startsWith("http")) return item.getData().selected();
            if (!item.getData().equal(date)) item.setData(parseProgrammeGuide(requestString(url, Constant.TIMEOUT_EPG), source, item, date, timeZone));
            return item.getData().selected();
        });
    }

    static Epg parseProgrammeGuide(String body, Live source, Channel channel, String date, TimeZone zone) throws Exception {
        String text = body.trim();
        if (text.startsWith("\uFEFF")) text = text.substring(1).trim();
        if (text.startsWith("<")) {
            return EpgParser.readDay(text, source, channel, date, zone, isChannelEndpoint(source, channel));
        }
        return Epg.objectFrom(text, channel.getTvgId(), createTimeFormats(zone), date);
    }

    private static boolean isChannelEndpoint(Live source, Channel selected) {
        if (source == null) return true;
        String endpoint = selected.getEpg();
        for (String configured : source.getEpg().split(",")) {
            if (endpoint.equals(configured.trim())) return false;
        }
        for (Group group : source.getGroups()) {
            for (Channel channel : group.getChannel()) {
                if (!selected.getTvgId().equals(channel.getTvgId()) && endpoint.equals(channel.getEpg())) return false;
            }
        }
        return true;
    }

    public boolean hasHistory(Live source, Channel channel) {
        return channel.hasCatchup() && EpgDay.days(channel.getCatchup().getDays()) > 0
                && (channel.getEpg().contains("{date}") || !source.getEpgXml().isEmpty());
    }

    public List<String> historyDates(Channel channel) {
        TimeZone zone = epgTimeZone(channel);
        return EpgDay.previousDates(zone, System.currentTimeMillis(), channel.getCatchup().getDays());
    }

    public void getHistoryEpg(Live source, Channel channel, String date, Consumer<Epg> delivery) {
        TimeZone zone = epgTimeZone(channel);
        HttpCallScope calls = new HttpCallScope();
        tasks.submit("epg-history", () -> calls.call(() -> loadHistory(source, channel, date, zone)),
                Constant.TIMEOUT_EPG + Constant.TIMEOUT_EPG, delivery, error -> new Epg(), calls::close);
    }

    public void cancelHistoryEpg() {
        tasks.cancel("epg-history");
    }

    private Epg loadHistory(Live source, Channel channel, String date, TimeZone zone) throws Exception {
        String template = channel.getEpg();
        if (template.contains("{date}")) {
            String url = UrlUtil.normalize(template.replace("{date}", date), "");
            if (url.startsWith("http")) {
                try {
                    EpgDay day = new EpgDay(date, zone);
                    Epg result = parseProgrammeGuide(requestString(url, Constant.TIMEOUT_EPG), source, channel, date, zone);
                    List<EpgData> programmes = new ArrayList<>(result.getList());
                    programmes.removeIf(item -> !day.contains(item));
                    programmes.sort(java.util.Comparator.comparingLong(EpgData::getStartTime));
                    if (!programmes.isEmpty()) {
                        result.setList(programmes);
                        return result;
                    }
                } catch (Exception error) {
                    HttpCallScope.throwIfCancelled();
                    if (source.getEpgXml().isEmpty()) throw error;
                }
            }
        }
        return EpgParser.getHistory(source, channel, date, zone);
    }

    private String requestString(String url, int timeout) throws Exception {
        Map<String, String> headers = UrlUtil.getTagHeaders(url);
        Request request = new Request.Builder().url(UrlUtil.stripTag(url)).headers(Headers.of(headers)).build();
        Call call = OkHttp.client(timeout).newCall(request);
        return requestString(call);
    }

    String requestString(Call call) throws Exception {
        HttpCallScope.track(call);
        if (Thread.currentThread().isInterrupted()) call.cancel();
        try (Response response = call.execute()) {
            if (!response.isSuccessful()) throw new IOException(response.code() + " " + response.message());
            ResponseBody body = response.body();
            return body == null ? "" : body.string();
        }
    }

    public void cancelFallback() {
        for (String key : fallbackTasks) tasks.cancel(key);
        fallbackTasks.clear();
    }

    /** Prefer playlists already in memory. Resolve unopened subscriptions off the UI thread. */
    public void findFallback(Channel selected, java.util.Set<String> visited, Consumer<Channel> done) {
        cancelFallback();
        LiveConfig config = LiveConfig.get();
        List<Live> sources = config.getLives();
        sources.removeIf(source -> source == config.getHome() || visited.contains(source.getName()));
        if (sources.isEmpty()) {
            done.accept(null);
            return;
        }
        sources.sort(java.util.Comparator.comparing(source -> source.getGroups().isEmpty()));
        for (Live source : sources) {
            String key = "fallback:" + source.getName();
            fallbackTasks.add(key);
            Live draft = source.playlistCopy(false);
            HttpCallScope calls = new HttpCallScope();
            AtomicBoolean started = new AtomicBoolean();
            tasks.submit(key, () -> calls.call(() -> {
                started.set(true);
                LiveParser.start(draft);
                return LiveFallback.find(selected, draft);
            }), 5000, result -> {
                fallbackTasks.remove(key);
                // A source still queued at the deadline was never tried; keep it for the next failure.
                if (started.get()) visited.add(source.getName());
                if (result != null) {
                    cancelFallback();
                    done.accept(result);
                } else if (fallbackTasks.isEmpty()) done.accept(null);
            }, error -> null, calls::close);
        }
    }

    public void getUrl(Channel item) {
        cancelFallback();
        Channel request = snapshot(item);
        request.setReplay(false);
        submitUrl(() -> {
            if (!JianPian.supports(UrlUtil.scheme(request.getCurrent()))) Source.get().stop();
            request.setUrl(UrlUtil.normalize(Source.get().fetch(request), ""));
            return request;
        }, error -> urlFallback(request, error));
    }

    public void getUrl(Channel item, EpgData data) {
        cancelFallback();
        Channel request = snapshot(item);
        TimeZone timeZone = epgTimeZone(request);
        request.setReplay(true);
        submitUrl(() -> {
            request.setUrl(UrlUtil.normalize(request.getCatchup().format(request.getCurrent(), data, timeZone), ""));
            return request;
        }, error -> urlFallback(request, error));
    }

    private Channel snapshot(Channel item) {
        Channel request = Channel.create(item).group(item.getGroup());
        request.setLine(item.getLine());
        request.setUrl(item.getUrl());
        // A previous extraction error must not poison a successful replay URL.
        request.setMsg(null);
        request.setSelected(item.isSelected());
        return request;
    }

    private TimeZone epgTimeZone(Channel channel) {
        TimeZone zone = sourceTimeZone;
        if (zone == null) zone = Catchup.defaultTimeZone(channel.getCurrent(), defaultTimeZone);
        return resolveTimeZone(null, channel.getEpg(), zone);
    }

    private TimeZone resolveTimeZone(String value, String epg, TimeZone fallback) {
        try {
            if ((value == null || value.isEmpty()) && epg != null && epg.contains("serverTimeZone=")) value = Uri.parse(epg).getQueryParameter("serverTimeZone");
            if (value == null || value.isEmpty()) return fallback;
            TimeZone timeZone = TimeZone.getTimeZone(value);
            if ("GMT".equals(timeZone.getID()) && !isGmtTimeZone(value)) return fallback;
            return timeZone;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private boolean isGmtTimeZone(String value) {
        String normalized = value == null ? "" : value.trim().toUpperCase(Locale.US);
        return "GMT".equals(normalized) || "UTC".equals(normalized) || normalized.startsWith("GMT+") || normalized.startsWith("GMT-");
    }

    private SimpleDateFormat createDateFormat(TimeZone timeZone) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault());
        format.setTimeZone(timeZone);
        return format;
    }

    private static List<SimpleDateFormat> createTimeFormats(TimeZone timeZone) {
        List<SimpleDateFormat> formats = new ArrayList<>();
        formats.add(createTimeFormat("yyyy-MM-ddHH:mm", timeZone));
        formats.add(createTimeFormat("yyyy-MM-ddHH:mm:ss", timeZone));
        return formats;
    }

    private static SimpleDateFormat createTimeFormat(String pattern, TimeZone timeZone) {
        SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.getDefault());
        format.setTimeZone(timeZone);
        return format;
    }

    private void verify(Live item) {
        Iterator<Group> iterator = item.getGroups().iterator();
        while (iterator.hasNext()) if (iterator.next().isEmpty()) iterator.remove();
        if (item.getGroups().isEmpty() || item.getGroups().get(0).isKeep()) return;
        item.getGroups().add(0, Group.create(R.string.keep));
        LiveConfig.get().setKeep(item.getGroups());
    }

    private void submitLive(Live target, java.util.concurrent.Callable<Live> task) {
        HttpCallScope calls = new HttpCallScope();
        tasks.submit("live", () -> calls.call(task), Constant.TIMEOUT_LIVE, item -> {
            if (item.getGroups().isEmpty()) {
                live.setValue(item);
                return;
            }
            target.acceptPlaylist(item);
            sourceTimeZone = resolveTimeZone(target.getTimeZone(), target.getEpg(), null);
            live.setValue(target.recent());
        }, error -> {
            Live failed = new Live();
            if (error instanceof com.fongmi.android.tv.exception.ExtractException) failed.setLoadError(error.getMessage());
            return failed;
        }, calls::close);
    }

    private void submitEpg(java.util.concurrent.Callable<Epg> task) {
        HttpCallScope calls = new HttpCallScope();
        tasks.submit("epg", () -> calls.call(task), Constant.TIMEOUT_EPG, epg::setValue, error -> new Epg(), calls::close);
    }

    private void submitUrl(java.util.concurrent.Callable<Channel> task, java.util.function.Function<Throwable, Channel> fallback) {
        HttpCallScope calls = new HttpCallScope();
        urlTasks.submit("url", () -> calls.call(task), Constant.TIMEOUT_PARSE_LIVE, url::setValue, fallback, () -> {
            calls.close();
            Source.get().stop();
        });
    }

    private void submitXml(java.util.concurrent.Callable<Boolean> task) {
        HttpCallScope calls = new HttpCallScope();
        tasks.submit("xml", () -> calls.call(task), Constant.TIMEOUT_XML, xml::setValue, error -> false, calls::close);
    }

    private Channel urlFallback(Channel request, Throwable error) {
        String msg = error.getMessage();
        if (TextUtils.isEmpty(msg)) msg = App.get().getString(R.string.error_play_timeout);
        request.setMsg(msg);
        return request;
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        tasks.close();
        urlTasks.close();
        ThreadPools.shutdown(executor);
        ThreadPools.shutdown(urlExecutor);
    }
}
