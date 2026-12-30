package com.fongmi.android.tv.player.extractor;

import android.net.Uri;

import com.fongmi.android.tv.player.Source;
import com.fongmi.android.tv.utils.UrlUtil;
import com.github.catvod.net.HttpCallScope;
import com.github.catvod.utils.Path;
import com.p2p.P2PClass;

import java.io.InterruptedIOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.function.BooleanSupplier;

public class JianPian implements Source.Extractor {

    private P2PClass p2p;
    private String path, stagedPath;
    private enum State { PLAYING, PAUSED, STOPPED }
    private State state = State.STOPPED;

    @Override
    public boolean match(Uri uri) {
        return supports(UrlUtil.scheme(uri));
    }

    public static boolean supports(String scheme) {
        return "tvbox-xg".equals(scheme) || "jianpian".equals(scheme) || "ftp".equals(scheme)
                || "xg".equals(scheme) || "xgplay".equals(scheme);
    }

    @Override
    public String fetch(String url) throws Exception {
        return fetch(url, () -> true);
    }

    public synchronized String fetch(String url, BooleanSupplier current) throws Exception {
        checkCurrent(current);
        String next = decodePath(UrlUtil.stripTag(url));
        boolean reuse = next.equals(path);
        if (!reuse && path != null) {
            stop();
            remove(path);
            path = null;
        } else if (reuse && state == State.PLAYING) {
            // A retry or player switch resumes the registered task without evicting its data.
            pause(path);
            state = State.PAUSED;
        }
        checkCurrent(current);
        start(next, !reuse);
        path = next;
        state = State.PLAYING;
        try {
            String local = playbackUrl(next);
            checkCurrent(current);
            return local;
        } catch (Exception failure) {
            // Cancellation can arrive during a native call. Pause before releasing
            // this lock so cleanup can never touch the replacement episode.
            pause(path);
            state = State.PAUSED;
            throw failure;
        }
    }

    /** Register a separate path without pausing or clearing the playing task. */
    public synchronized String stage(String url, BooleanSupplier current) throws Exception {
        checkCurrent(current);
        String next = decodePath(UrlUtil.stripTag(url));
        if (next.equals(path) && state == State.PLAYING) return playbackUrl(next);
        stagedPath = next;
        start(next, !next.equals(path));
        checkCurrent(current);
        return playbackUrl(next);
    }

    public synchronized void finishStage(boolean commit) {
        if (stagedPath == null) return;
        String retired = commit ? path : stagedPath;
        if (commit) {
            path = stagedPath;
            state = State.PLAYING;
        }
        stagedPath = null;
        if (retired == null || retired.equals(path) && (commit || state == State.PLAYING)) return;
        try {
            pause(retired);
            if (!retired.equals(path)) remove(retired);
        } catch (Exception error) {
            com.fongmi.android.tv.utils.ThreadPools.log(error, "Failed to retire JianPian task");
        }
    }

    private static void checkCurrent(BooleanSupplier current) throws InterruptedIOException {
        HttpCallScope.throwIfCancelled();
        if (!current.getAsBoolean()) throw new InterruptedIOException("Superseded JianPian request");
    }

    void start(String next, boolean register) throws Exception {
        if (p2p == null) p2p = new P2PClass();
        byte[] encoded = next.getBytes("GBK");
        p2p.P2Pdoxstart(encoded);
        if (register) p2p.P2Pdoxadd(encoded);
    }

    void pause(String value) throws Exception {
        p2p.P2Pdoxpause(value.getBytes("GBK"));
    }

    void remove(String value) throws Exception {
        p2p.P2Pdoxdel(value.getBytes("GBK"));
    }

    String playbackUrl(String value) throws Exception {
        String name = Uri.parse(value).getLastPathSegment();
        return "http://127.0.0.1:" + p2p.port + "/" + URLEncoder.encode(name == null ? "" : name, "GBK");
    }

    static String decodePath(String url) throws java.io.UnsupportedEncodingException {
        int end = url.indexOf('|');
        String path = end < 0 ? url : url.substring(0, end);
        return URLDecoder.decode(path.replace("+", "%2B"), "UTF-8")
                .replaceFirst("(?i)^jianpian://pathtype=url&path=", "")
                .replaceFirst("(?i)^tvbox-xg:(?://)?", "")
                .replaceFirst("(?i)^xg(?:play)?://", "ftp://");
    }

    @Override
    public synchronized void stop() {
        try {
            if (path == null || state == State.STOPPED) return;
            if (state == State.PLAYING) pause(path);
            state = State.STOPPED;
            clearCache();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    void clearCache() {
        Path.clear(Path.jpa());
    }

    @Override
    public synchronized void exit() {
        clearCache();
    }
}
