package com.fongmi.android.tv.api.config;

import android.net.Uri;
import android.os.Looper;

import androidx.media3.common.C;
import androidx.media3.datasource.DataSpec;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.bean.Episode;
import com.fongmi.android.tv.bean.Flag;
import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Vod;
import com.fongmi.android.tv.event.ErrorEvent;
import com.fongmi.android.tv.player.PlayerType;
import com.fongmi.android.tv.player.engine.ExoTestPlayer;
import com.fongmi.android.tv.player.exo.MyOkhttpDataSource;
import com.fongmi.android.tv.player.resolver.ResolveRequest;
import com.fongmi.android.tv.player.resolver.SpiderPlaybackGateway;
import com.fongmi.android.tv.player.resolver.VodPlaybackResolver;
import com.fongmi.android.tv.player.session.DefaultPlayerSession;
import com.fongmi.android.tv.player.session.PlaybackItem;
import com.fongmi.android.tv.player.vod.DefaultPlaybackItemFactory;
import com.fongmi.android.tv.player.vod.StartPolicy;
import com.fongmi.android.tv.player.vod.TestVodFlow;
import com.fongmi.android.tv.player.vod.VodRecoveryFlow;
import com.fongmi.android.tv.player.vod.VodEpisode;
import com.fongmi.android.tv.player.vod.VodPlaybackCoordinator;
import com.fongmi.android.tv.player.vod.VodPlaybackPhase;
import com.fongmi.android.tv.repository.SpiderRepository;
import com.github.catvod.net.OkHttp;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import fi.iki.elonen.NanoHTTPD;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk = 28, manifest = org.robolectric.annotation.Config.NONE,
        application = VodApiIntegrationTest.TestApp.class)
public class VodApiIntegrationTest {
    public static class TestApp extends App {
        @Override public void onCreate() { /* Only the loopback servers should run. */ }
    }

    private static final String TITLE = "星海 + A&B";
    private final SpiderRepository repo = SpiderRepository.get();
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private final List<String> published = new ArrayList<>();
    private final DefaultPlaybackItemFactory factory = new DefaultPlaybackItemFactory(() -> null);
    private final ExoTestPlayer exo = new ExoTestPlayer();
    private final DefaultPlayerSession session = new DefaultPlayerSession(exo.engine);
    private final VodPlaybackResolver resolver = new VodPlaybackResolver(Executors.newSingleThreadExecutor(),
            App::post, new SpiderPlaybackGateway(), result -> published.add(result.getKey()), result -> false);
    private final VodPlaybackCoordinator player = new VodPlaybackCoordinator(resolver, factory, session);
    private TestVodFlow playback;
    private VodConfig previous;
    private Site first, second;
    private volatile String failAt;
    private volatile boolean parseBackup, delaySearch;
    private final CountDownLatch searchStarted = new CountDownLatch(1);
    private final CountDownLatch releaseSearch = new CountDownLatch(1);
    private volatile String backupEpisodes = "第1集$ep1#第2集$ep2";

    private final NanoHTTPD server = new NanoHTTPD("127.0.0.1", 0) {
        @Override public Response serve(IHTTPSession request) {
            String path = request.getUri();
            String owner = path.split("/")[1];
            Map<String, String> params = request.getParms();
            Map<String, String> headers = request.getHeaders();
            String operation = (path.endsWith(".ts") || path.endsWith(".mp4")) ? "media" : path.endsWith("/parse") ? "parse"
                    : params.containsKey("wd") ? "search"
                    : params.containsKey("ids") ? "detail" : "play";
            String call = owner + "/" + operation;
            calls.add(call);
            if (!("sid=" + owner).equals(headers.get("cookie"))) return error(Response.Status.FORBIDDEN);
            if (call.equals(failAt)) return error(Response.Status.INTERNAL_ERROR);
            switch (operation) {
                case "search":
                    if (delaySearch && owner.equals("a")) {
                        searchStarted.countDown();
                        try { releaseSearch.await(10, TimeUnit.SECONDS); }
                        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                    if (!TITLE.equals(params.get("wd")) || !"2".equals(params.get("pg"))
                            || !"false".equals(params.get("quick"))) return error(Response.Status.BAD_REQUEST);
                    return listing(null);
                case "detail":
                    if (!"detail".equals(params.get("ac")) || !"same-id".equals(params.get("ids")))
                        return error(Response.Status.BAD_REQUEST);
                    if (owner.equals("direct")) return listing("第1集$" + base() + "/direct/film.mp4");
                    return listing(owner.equals("a") ? "第1集$ep1#第2集$ep2" : backupEpisodes);
                case "parse":
                    if (!(base() + "/b/watch/ep2").equals(params.get("url"))
                            || !"player".equals(headers.get("x-parser"))) return error(Response.Status.BAD_REQUEST);
                    return json(Map.of("data", Map.of("url", base() + "/b/resolved.ts",
                            "header", Map.of("X-Media", "b"))));
                case "play":
                    if (owner.equals("b") && parseBackup) {
                        return json(Map.of("parse", 1, "playUrl", "json:" + base() + "/b/parse?url=",
                                "url", base() + "/b/watch/" + params.get("play"), "header", Map.of("X-Parser", "player")));
                    }
                    if (!"HD".equals(params.get("flag"))) return error(Response.Status.BAD_REQUEST);
                    return json(Map.of("parse", 0, "url", "/" + owner + "/" + params.get("play") + ".ts",
                            "header", Map.of("X-Media", owner)));
                default:
                    if (!owner.equals(headers.get("x-media"))) return error(Response.Status.UNAUTHORIZED);
                    return newFixedLengthResponse(Response.Status.OK, "video/mp2t", path);
            }
        }

        private Response listing(String episodes) {
            JsonObject vod = new JsonObject();
            vod.addProperty("vod_id", "same-id");
            vod.addProperty("vod_name", TITLE);
            vod.addProperty("vod_pic", "poster.jpg");
            if (episodes != null) {
                vod.addProperty("vod_play_from", "HD");
                vod.addProperty("vod_play_url", episodes);
            }
            return json(Map.of("pagecount", 4, "list", List.of(vod)));
        }

        private Response json(Object value) {
            return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", App.gson().toJson(value));
        }

        private Response error(Response.Status status) {
            return newFixedLengthResponse(status, MIME_PLAINTEXT, status.getDescription());
        }
    };

    private String base() { return "http://127.0.0.1:" + server.getListeningPort(); }

    @Before public void start() throws Exception {
        previous = VodConfig.get();
        server.start(3000, true);
        JsonObject merged = new JsonObject();
        int cid = 0;
        for (String owner : List.of("a", "b", "direct")) {
            boolean direct = owner.equals("direct");
            String api = base() + "/" + owner + "/api";
            Map<String, String> headers = direct ? Map.of("Cookie", "sid=direct", "X-Media", "direct")
                    : Map.of("Cookie", "sid=" + owner);
            Map<String, Object> site = Map.of("name", "同名站点", "key", "shared", "type", direct ? 1 : 4,
                    "api", api, "header", headers);
            ConfigMerger.vod(merged, App.gson().toJsonTree(Map.of("sites", List.of(site))).getAsJsonObject(),
                    new Config().id(++cid));
        }
        VodConfig config = new VodConfig();
        for (JsonElement item : merged.getAsJsonArray("sites")) {
            config.addSite(Site.objectFrom(item), "", Collections.emptyMap());
        }
        VodConfig.publish(config);
        first = config.getSite("1@shared");
        second = config.getSite("2@shared");
        assertNotSame(first, second);
    }

    @After public void close() {
        releaseSearch.countDown();
        if (playback != null) playback.flow.close();
        else player.close();
        resolver.close();
        server.stop();
        VodConfig.publish(previous);
    }

    private Vod search(Site site) throws Exception {
        Result result = repo.searchTitles(site, TITLE, false, "2", null);
        assertEquals(4, result.getPageCount().intValue());
        assertEquals(1, result.getList().size());
        Vod hit = result.getList().get(0);
        assertSame(site, hit.getSite());
        assertEquals(site.getApi().replace("/api", "/poster.jpg"), hit.getVodPic());
        return hit;
    }

    private Flag detail(Vod hit) throws Exception {
        Result result = repo.detailContent(hit.getSiteKey(), hit.getVodId());
        return result.getList().get(0).getVodFlags().get(0);
    }

    private static void await(BooleanSupplier done) throws Exception {
        for (int i = 0; i < 500; i++) {
            shadowOf(Looper.getMainLooper()).idle();
            if (done.getAsBoolean()) return;
            Thread.sleep(10);
        }
        fail("Timed out waiting for VOD callback");
    }

    private void play(Site site, Flag flag, int index, StartPolicy policy) throws Exception {
        List<VodEpisode> episodes = new ArrayList<>();
        for (Episode item : flag.getEpisodes()) {
            String key = site.getKey();
            episodes.add(new VodEpisode(VodEpisode.identity(key, flag.getFlag(), item.getName(), item.getUrl()),
                    key, flag.getFlag(), item.getName(), item.getUrl()));
        }
        player.setEpisodes(episodes);
        player.play(index, policy);
        await(() -> player.state().getPhase() != VodPlaybackPhase.RESOLVING);
        if (player.state().getPhase() == VodPlaybackPhase.ERROR) throw new AssertionError(player.state().getError());
        exo.ready(exo.start);
    }

    private String segment() throws Exception {
        PlaybackItem item = session.state().getItem();
        MyOkhttpDataSource source = new MyOkhttpDataSource.Factory(OkHttp.client()).createDataSource();
        try {
            source.open(new DataSpec.Builder().setUri(Uri.parse(item.getUrl())).setHttpRequestHeaders(item.getHeaders()).build());
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4];
            int count;
            while ((count = source.read(buffer, 0, buffer.length)) != C.RESULT_END_OF_INPUT) bytes.write(buffer, 0, count);
            return bytes.toString("UTF-8");
        } finally { source.close(); }
    }

    @Test public void searchDetailPlaybackAndNextEpisodeUseScopedApiAndHeaders() throws Exception {
        Flag flag = detail(search(first));
        play(first, flag, 0, StartPolicy.FRESH);
        assertEquals("/a/ep1.ts", segment());
        player.play(1, StartPolicy.FRESH);
        await(() -> player.state().getPhase() == VodPlaybackPhase.BUFFERING);
        exo.ready(0);
        assertEquals("/a/ep2.ts", segment());
        assertEquals(List.of("a/search", "a/detail", "a/play", "a/media", "a/play", "a/media"), calls);
    }

    private Flag watchingSecondEpisode() throws Exception {
        Flag current = detail(search(first));
        play(first, current, 1, StartPolicy.FRESH);
        exo.position = 42000;
        assertTrue(player.hasWorkingSource());
        return current;
    }

    private boolean select(Flag current, Vod target) throws Exception {
        AtomicReference<Boolean> complete = new AtomicReference<>();
        resolver.backups().stage(current, "第2集", target, complete::set);
        await(() -> complete.get() != null);
        return complete.get();
    }

    private boolean preflight(ResolveRequest request) throws Exception {
        AtomicReference<Boolean> complete = new AtomicReference<>();
        resolver.stage(request, factory::preflight, complete::set);
        await(() -> complete.get() != null);
        return complete.get();
    }

    private void assertOldSource() throws Exception {
        assertEquals(List.of("1@shared"), published);
        assertTrue(player.hasWorkingSource());
        assertEquals(42000, player.currentPosition());
        assertEquals("/a/ep2.ts", segment());
    }

    @Test public void switchingSubscriptionsReusesDetailAndPlayerAndSamplesLatestPosition() throws Exception {
        Flag current = watchingSecondEpisode();
        Vod backup = search(second);
        assertTrue(select(current, backup));
        ResolveRequest request = resolver.backups().selectedRoute();
        assertEquals("2@shared", request.getSiteKey());
        assertEquals("ep2", request.getEpisodeUrl());
        assertTrue(preflight(request));
        assertOldSource();
        exo.position = 46000;
        Result cached = resolver.backups().takeDetail(second.getKey(), backup.getVodId(), "switch");
        assertNotNull(cached);
        assertEquals("switch", cached.getRequestToken());
        assertNull(resolver.backups().takeDetail(second.getKey(), backup.getVodId(), "again"));
        play(second, cached.getList().get(0).getVodFlags().get(0), 1, StartPolicy.KEEP_CURRENT_POSITION);
        assertEquals(46000, exo.start);
        assertEquals("/b/ep2.ts", segment());
        assertEquals(List.of("1@shared", "2@shared"), published);
        assertEquals(List.of("a/search", "a/detail", "a/play", "b/search", "b/detail", "b/play",
                "a/media", "b/media"), calls);
    }

    @Test public void searchFailureDoesNotPreventSameIdOnSecondSubscription() throws Exception {
        failAt = "a/search";
        assertThrows(IOException.class, () -> search(first));
        Flag flag = detail(search(second));
        play(second, flag, 0, StartPolicy.FRESH);
        assertEquals("/b/ep1.ts", segment());
        assertEquals(List.of("a/search", "b/search", "b/detail", "b/play", "b/media"), calls);
    }

    @Test public void failedBackupDetailNeverRequestsPlayerOrStopsCurrentVideo() throws Exception {
        Flag current = watchingSecondEpisode();
        failAt = "b/detail";
        assertFalse(select(current, search(second)));
        assertNull(resolver.backups().selectedRoute());
        assertOldSource();
        assertFalse(calls.contains("b/play"));
    }

    @Test public void missingEpisodeDoesNotSilentlyStartFirstEpisodeOfBackup() throws Exception {
        Flag current = watchingSecondEpisode();
        backupEpisodes = "第1集$ep1#第3集$ep3";
        assertFalse(select(current, search(second)));
        assertOldSource();
        assertTrue(calls.contains("b/detail"));
        assertFalse(calls.contains("b/play"));
    }

    @Test public void failedPlayerRequestCanBeRetriedWithoutRepeatingSearch() throws Exception {
        Flag current = watchingSecondEpisode();
        Vod backup = search(second);
        failAt = "b/play";
        assertFalse(select(current, backup));
        assertOldSource();
        failAt = null;
        assertTrue(select(current, backup));
        assertTrue(preflight(resolver.backups().selectedRoute()));
        assertEquals(1, Collections.frequency(calls, "b/search"));
        assertEquals(2, Collections.frequency(calls, "b/play"));
        assertOldSource();
    }

    @Test public void stagedUrlCannotBeUsedForAnotherEpisode() throws Exception {
        Flag current = watchingSecondEpisode();
        Vod backup = search(second);
        assertTrue(select(current, backup));
        assertTrue(preflight(resolver.backups().selectedRoute()));
        Result cached = resolver.backups().takeDetail(second.getKey(), backup.getVodId(), "different");
        play(second, cached.getList().get(0).getVodFlags().get(0), 0, StartPolicy.FRESH);
        assertEquals(0, exo.start);
        assertEquals("/b/ep1.ts", segment());
        assertEquals(2, Collections.frequency(calls, "b/play"));
    }

    @Test public void jsonParserReceivesPlayerHeadersAndReturnsAuthorizedMedia() throws Exception {
        parseBackup = true;
        Flag flag = detail(search(second));
        play(second, flag, 1, StartPolicy.FRESH);
        assertEquals("/b/resolved.ts", segment());
        assertEquals(List.of("b/search", "b/detail", "b/play", "b/parse", "b/media"), calls);
    }

    @Test public void finalJsonFailureLeavesOldEngineAndUrlUntouched() throws Exception {
        Flag current = watchingSecondEpisode();
        parseBackup = true;
        failAt = "b/parse";
        assertTrue(select(current, search(second)));
        assertFalse(preflight(resolver.backups().selectedRoute()));
        assertOldSource();
        assertEquals(List.of("a/search", "a/detail", "a/play", "b/search", "b/detail", "b/play",
                "b/parse", "a/media"), calls);
    }

    @Test public void speculativeNextEpisodeReusesPlaybackResponseOnlyForMatchingRoute() throws Exception {
        Flag flag = detail(search(first));
        play(first, flag, 0, StartPolicy.FRESH);
        AtomicReference<Boolean> ready = new AtomicReference<>();
        resolver.stage(new ResolveRequest(1, first.getKey(), "HD", "ep2"), factory::preflight, ready::set, true);
        await(() -> ready.get() != null);
        assertTrue(ready.get());
        assertEquals(base() + "/a/ep2.ts", resolver.stagedItem().getUrl());
        assertEquals("/a/ep1.ts", segment());
        assertEquals(List.of(first.getKey()), published);
        assertTrue(player.next());
        await(() -> player.state().getPhase() == VodPlaybackPhase.BUFFERING);
        exo.ready(0);
        assertNull(resolver.stagedItem());
        assertEquals("/a/ep2.ts", segment());
        assertEquals(List.of("a/search", "a/detail", "a/play", "a/play", "a/media", "a/media"), calls);
    }

    @Test public void speculativeParserNeverOpensInteractiveRouteOverCurrentPlayback() throws Exception {
        watchingSecondEpisode();
        parseBackup = true;
        AtomicReference<Boolean> ready = new AtomicReference<>();
        resolver.stage(new ResolveRequest(1, second.getKey(), "HD", "ep2"), factory::preflight, ready::set, true);
        await(() -> ready.get() != null);
        assertFalse(ready.get());
        assertNull(resolver.stagedItem());
        assertOldSource();
        assertFalse(calls.contains("b/parse"));
    }

    @Test public void repeatedWarmupAndManualSwitchShareSingleStandbyRequest() throws Exception {
        Flag current = watchingSecondEpisode();
        Vod backup = search(second);
        resolver.backups().prepareOther(current, "第2集", backup);
        resolver.backups().prepareOther(current, "第2集", backup);
        await(() -> resolver.backups().ready("第2集", backup));
        assertTrue(select(current, backup));
        assertTrue(preflight(resolver.backups().selectedRoute()));
        Result cached = resolver.backups().takeDetail(second.getKey(), backup.getVodId(), "warm");
        play(second, cached.getList().get(0).getVodFlags().get(0), 1, StartPolicy.KEEP_CURRENT_POSITION);
        assertEquals("/b/ep2.ts", segment());
        assertEquals(1, Collections.frequency(calls, "b/detail"));
        assertEquals(1, Collections.frequency(calls, "b/play"));
    }

    @Test public void cancelledSlowSearchReleasesWorkerForAnotherSubscription() throws Exception {
        delaySearch = true;
        AtomicReference<okhttp3.Call> active = new AtomicReference<>();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try {
            Future<Result> slow = worker.submit(() -> repo.searchTitles(first, TITLE, false, "2", active::set));
            assertTrue(searchStarted.await(5, TimeUnit.SECONDS));
            active.get().cancel();
            ExecutionException failure = assertThrows(ExecutionException.class, () -> slow.get(3, TimeUnit.SECONDS));
            assertTrue(failure.getCause() instanceof IOException);
            Vod hit = worker.submit(() -> search(second)).get(3, TimeUnit.SECONDS);
            assertSame(second, hit.getSite());
            assertEquals(List.of("a/search", "b/search"), calls);
        } finally {
            releaseSearch.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(3, TimeUnit.SECONDS));
        }
    }

    // The Activity normally dispatches source work asynchronously. Drain it outside
    // the playback observer so the loopback requests can pump the main looper.
    private static final class Recovery implements VodRecoveryFlow.Port {
        boolean automatic = true;
        int switches, errors;
        ErrorEvent reason;

        @Override public boolean mayRecover() { return true; }
        @Override public int playerType() { return PlayerType.EXO; }
        @Override public boolean mayChangeSource() { return automatic; }
        @Override public boolean hasAlternative() { return automatic; }
        @Override public void stopWithError(ErrorEvent error, boolean advancing) { reason = error; }
        @Override public void recoverSource() { switches++; }
        @Override public boolean hasRecoveryWork() { return switches > 0; }
        @Override public void showError(ErrorEvent error) { errors++; }
        @Override public boolean isSourceSwitching() { return false; }
        @Override public boolean usesParse() { return false; }
        @Override public boolean selectNextParse() { return false; }
        @Override public boolean selectNextFlag() { return false; }
        @Override public void started() {}
        @Override public void capturePosition() {}
        @Override public void cancelSourceWork() {}
        @Override public void cancelled() {}
        @Override public void retry() { fail(); }
        @Override public void toggleDecode() { fail(); }
        @Override public void reloadExo(ErrorEvent error) { fail(); }
        @Override public void switchPlayer(ErrorEvent error) { fail(); }
        @Override public void resetParse() { fail(); }
        @Override public void continueSourceSwitch() { fail(); }
    }

    private final Recovery recovery = new Recovery();

    private Flag monitoredPlayback() throws Exception {
        playback = new TestVodFlow(player, recovery);
        return watchingSecondEpisode();
    }

    private void completeRecovery(Flag current, long expectedPosition) throws Exception {
        assertEquals(1, recovery.switches);
        assertEquals(0, recovery.errors);
        assertTrue(playback.recovery.isRecovering());
        Vod backup = search(second);
        assertTrue(select(current, backup));
        assertTrue(preflight(resolver.backups().selectedRoute()));
        Result cached = resolver.backups().takeDetail(second.getKey(), backup.getVodId(), "retry");
        Flag flag = cached.getList().get(0).getVodFlags().get(0);
        play(second, flag, flag.getEpisodes().indexOf(flag.find("第2集", true)), StartPolicy.KEEP_CURRENT_POSITION);
        assertEquals(expectedPosition, exo.start);
        assertEquals("/b/ep2.ts", segment());
        assertFalse(playback.recovery.isRecovering());
        assertEquals(List.of("1@shared", "2@shared"), published);
    }

    @Test public void unavailableMediaCanBeReplacedWithSameEpisodeFromOtherSite() throws Exception {
        Flag current = monitoredPlayback();
        failAt = "a/media";
        assertThrows(IOException.class, this::segment);
        exo.fail();
        completeRecovery(current, 42000);
        assertEquals(List.of("a/search", "a/detail", "a/play", "a/media",
                "b/search", "b/detail", "b/play", "b/media"), calls);
    }

    @Test public void frozenReadySwitchesOnceAtTenSecondsAndMatchesReversedEpisodes() throws Exception {
        Flag current = monitoredPlayback();
        backupEpisodes = "第2集$ep2#第1集$ep1";
        playback.sampleSeconds(0, 9);
        assertEquals(0, recovery.switches);
        playback.sampleSeconds(10, 30);
        assertTrue(recovery.reason.isTimeout());
        completeRecovery(current, 42000);
        assertEquals(List.of("a/search", "a/detail", "a/play", "b/search", "b/detail", "b/play", "b/media"), calls);
    }

    @Test public void bufferingWaitsFifteenSecondsBeforeSwitching() throws Exception {
        Flag current = monitoredPlayback();
        exo.buffering();
        playback.sampleSeconds(0, 14);
        assertEquals(0, recovery.switches);
        playback.sampleSeconds(15, 15);
        completeRecovery(current, 42000);
    }

    @Test public void failureWhileWarmingDoesNotAlsoFireStallSwitch() throws Exception {
        Flag current = monitoredPlayback();
        playback.sampleSeconds(0, 6);
        exo.position = 43000;
        exo.fail();
        playback.sampleSeconds(7, 25);
        assertFalse(recovery.reason.isTimeout());
        completeRecovery(current, 43000);
    }

    @Test public void disabledSwitchingWaitsForPatientBufferTimeoutAndReportsOnce() throws Exception {
        recovery.automatic = false;
        monitoredPlayback();
        exo.buffering();
        playback.sampleSeconds(0, 59);
        assertEquals(0, recovery.errors);
        playback.sampleSeconds(60, 90);
        assertEquals(1, recovery.errors);
        assertEquals(0, recovery.switches);
        assertEquals(List.of("a/search", "a/detail", "a/play"), calls);
    }

    @Test public void pauseDuringFreezeRestartsTimeoutOnlyAfterResume() throws Exception {
        Flag current = monitoredPlayback();
        playback.sampleSeconds(0, 8);
        player.pause();
        playback.sampleSeconds(9, 80);
        assertEquals(0, recovery.switches);
        player.play();
        exo.ready(42000);
        playback.sampleSeconds(81, 90);
        assertEquals(0, recovery.switches);
        playback.sampleSeconds(91, 91);
        completeRecovery(current, 42000);
    }

    @Test public void engineFailureWithAutomaticSwitchDisabledStopsOnce() throws Exception {
        recovery.automatic = false;
        monitoredPlayback();
        exo.fail();
        playback.sampleSeconds(0, 60);
        assertEquals(1, recovery.errors);
        assertEquals(0, recovery.switches);
        assertEquals(VodPlaybackPhase.ERROR, player.state().getPhase());
        assertFalse(playback.recovery.isRecovering());
        assertEquals(List.of("a/search", "a/detail", "a/play"), calls);
    }

    @Test public void directSitePlaysDetailUrlWithoutCallingPlayerApi() throws Exception {
        Site direct = VodConfig.get().getSite("3@shared");
        Flag flag = detail(search(direct));
        play(direct, flag, 0, StartPolicy.FRESH);
        assertEquals("/direct/film.mp4", segment());
        assertEquals(List.of("direct/search", "direct/detail", "direct/media"), calls);
    }

    @Test public void reversedCatalogSelectsEpisodeByNameInsteadOfListIndex() throws Exception {
        Flag current = watchingSecondEpisode();
        backupEpisodes = "第2集$second#第1集$first";
        Vod backup = search(second);
        assertTrue(select(current, backup));
        ResolveRequest route = resolver.backups().selectedRoute();
        assertEquals("second", route.getEpisodeUrl());
        assertTrue(preflight(route));
        Result cached = resolver.backups().takeDetail(second.getKey(), backup.getVodId(), "reverse");
        Flag flag = cached.getList().get(0).getVodFlags().get(0);
        int index = flag.getEpisodes().indexOf(flag.find("第2集", true));
        assertEquals(0, index);
        play(second, flag, index, StartPolicy.KEEP_CURRENT_POSITION);
        assertEquals("/b/second.ts", segment());
        assertEquals(42000, exo.start);
        assertEquals(1, Collections.frequency(calls, "b/play"));
    }

    @Test public void cancellingPreparedSwitchRequiresFreshUrlOnReselection() throws Exception {
        Flag current = watchingSecondEpisode();
        Vod backup = search(second);
        assertTrue(select(current, backup));
        assertTrue(preflight(resolver.backups().selectedRoute()));
        resolver.cancelStage();
        resolver.backups().cancelSelection();
        assertNull(resolver.backups().selectedRoute());
        assertOldSource();
        failAt = "b/play";
        assertFalse(select(current, backup));
        assertEquals(2, Collections.frequency(calls, "b/play"));
        assertOldSource();
    }
}
