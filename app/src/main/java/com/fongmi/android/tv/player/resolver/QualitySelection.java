package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.bean.Url;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Page-local selection. A different episode or line gets a fresh retry budget. */
public final class QualitySelection {
    private static final Pattern HEIGHT = Pattern.compile("(?i)(?<![0-9])(2160|1440|1080|720|540|480|360|240|4K|2K)(?![0-9])");
    private final Set<Integer> tried = new HashSet<>();
    private ResolveRequest active;
    private int preferred, selected;
    private String[] labels = {}, addresses = {};

    synchronized QualitySelection fork() {
        QualitySelection copy = new QualitySelection();
        copy.preferred = preferred;
        return copy;
    }

    synchronized void adopt(ResolveRequest request, QualitySelection prepared) {
        active = request;
        tried.clear();
        selected = prepared.selected;
        labels = prepared.labels;
        addresses = prepared.addresses;
    }

    synchronized void begin(ResolveRequest request) {
        if (active == null || !active.getSiteKey().equals(request.getSiteKey())
                || !active.getFlag().equals(request.getFlag()) || !active.getEpisodeUrl().equals(request.getEpisodeUrl())) {
            tried.clear();
            selected = preferred;
            labels = addresses = new String[0];
        }
        active = request;
    }

    public synchronized void choose(int index) {
        tried.clear();
        preferred = selected = index;
    }

    synchronized void apply(ResolveRequest request, Url urls) {
        if (request != active) throw new java.util.concurrent.CancellationException();
        int size = urls.getValues().size();
        labels = new String[size];
        addresses = new String[size];
        for (int i = 0; i < size; i++) {
            labels[i] = urls.n(i);
            addresses[i] = urls.v(i);
        }
        selected = urls.set(selected).getPosition();
    }

    public synchronized boolean available() { return next() >= 0; }

    public synchronized boolean advance() {
        int next = next();
        if (next < 0) return false;
        for (int i = 0; i < addresses.length; i++) {
            if (addresses[selected].equals(addresses[i])) tried.add(i);
        }
        selected = next;
        return true;
    }

    private int next() {
        if (selected < 0 || selected >= labels.length) return -1;
        int current = height(labels[selected]);
        int best = -1, lower = -1;
        for (int i = 0; i < labels.length; i++) {
            if (i == selected || tried.contains(i) || addresses[i].trim().isEmpty()
                    || addresses[i].equals(addresses[selected])) continue;
            int height = height(labels[i]);
            if (height > 0 && height < current && height > lower) {
                lower = height;
                best = i;
            } else if (best < 0) best = i;
        }
        return best;
    }

    private static int height(String label) {
        Matcher match = HEIGHT.matcher(label);
        if (!match.find()) return 0;
        String token = match.group();
        if ("4K".equalsIgnoreCase(token)) return 2160;
        if ("2K".equalsIgnoreCase(token)) return 1440;
        return Integer.parseInt(token);
    }
}
