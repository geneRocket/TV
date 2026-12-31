package com.fongmi.android.tv.db;

import android.content.Context;

import org.junit.rules.ExternalResource;
import org.robolectric.RuntimeEnvironment;

import java.util.UUID;

/** Each test owns its database file. Reopen drops Room's connection and instance caches. */
public final class PlaybackDatabase extends ExternalResource {
    private final String name = "playback-" + UUID.randomUUID() + ".db";
    private AppDatabase database;

    private Context context() { return RuntimeEnvironment.getApplication(); }

    public AppDatabase get() {
        if (database == null) database = AppDatabase.builder(context(), name).build();
        return database;
    }

    public void reopen() {
        if (database != null) database.close();
        database = null;
        get();
    }

    @Override protected void after() {
        if (database != null) database.close();
        context().deleteDatabase(name);
    }
}
