package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Display-only projection. History.copy() strips candidates before playback or storage. */
public final class RecentHistory extends History {
    public static final class Poster {
        public final String siteKey;
        public final String url;

        private Poster(History source) {
            siteKey = source.getSiteKey();
            url = source.getVodPic();
        }

        @Override public boolean equals(Object other) {
            if (!(other instanceof Poster)) return false;
            Poster that = (Poster) other;
            return siteKey.equals(that.siteKey) && url.equals(that.url);
        }

        @Override public int hashCode() { return 31 * siteKey.hashCode() + url.hashCode(); }
    }

    private final transient List<Poster> posters = new ArrayList<>();

    RecentHistory(History latest) {
        copyInto(latest, this);
    }

    void addPoster(History source) {
        posters.add(new Poster(source));
    }

    public static List<Poster> alternatives(History item) {
        if (!(item instanceof RecentHistory)) return Collections.emptyList();
        return Collections.unmodifiableList(((RecentHistory) item).posters);
    }
}
