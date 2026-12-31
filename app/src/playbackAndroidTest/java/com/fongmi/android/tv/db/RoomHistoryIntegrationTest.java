package com.fongmi.android.tv.db;

import android.app.Application;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.repository.HistoryStorage;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, application = Application.class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class RoomHistoryIntegrationTest {
    private final Context context = RuntimeEnvironment.getApplication();
    private final String name = "playback-" + UUID.randomUUID() + ".db";
    private static final String KEY = "site@@@series@@@1";

    private AppDatabase open() { return AppDatabase.builder(context, name).build(); }

    @After public void cleanup() { context.deleteDatabase(name); }

    private History row(long position) {
        History item = new History();
        item.setCid(1);
        item.setKey(KEY);
        item.setVodRemarks("第2集");
        item.setEpisodeUrl("episode-2");
        item.setPosition(position);
        item.setDuration(120000);
        item.setCreateTime(100);
        return item;
    }

    @Test public void asyncProgressSurvivesCloseAndReopen() throws Exception {
        ExecutorService writer = Executors.newSingleThreadExecutor();
        try (AppDatabase db = open()) {
            HistoryStorage storage = new HistoryStorage(db::getHistoryDao, key -> {}, () -> {},
                    writer, writer, System::currentTimeMillis, value -> value);
            storage.save(row(42000));
            History rewind = row(9000);
            rewind.setCreateTime(101);
            storage.saveAsync(rewind);
            writer.submit(() -> {}).get(10, TimeUnit.SECONDS);
        } finally {
            writer.shutdownNow();
        }
        try (AppDatabase db = open()) {
            History saved = db.getHistoryDao().find(1, KEY);
            assertEquals(9000, saved.getPosition());
            assertEquals("episode-2", saved.getEpisodeUrl());
            assertNull(db.getHistoryDao().find(2, KEY));
        }
    }

    @Test public void failedTransactionLeavesPreviousProgressOnDisk() {
        try (AppDatabase db = open()) {
            db.getHistoryDao().insertOrUpdate(row(21000));
            assertThrows(IllegalStateException.class, () -> db.runInTransaction((Runnable) () -> {
                db.getHistoryDao().insertOrUpdate(row(86000));
                throw new IllegalStateException("abort");
            }));
        }
        try (AppDatabase db = open()) {
            assertEquals(21000, db.getHistoryDao().find(1, KEY).getPosition());
        }
    }

    @Test public void upgradeFrom29RetainsHistoryAndValidatesSchema() throws Exception {
        try (InputStreamReader reader = new InputStreamReader(getClass().getResourceAsStream(
                "/com.fongmi.android.tv.db.AppDatabase/29.json"), StandardCharsets.UTF_8);
             SQLiteDatabase old = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null)) {
            JsonObject schema = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonObject("database");
            for (JsonElement element : schema.getAsJsonArray("entities")) {
                JsonObject entity = element.getAsJsonObject();
                String table = entity.get("tableName").getAsString();
                old.execSQL(entity.get("createSql").getAsString().replace("${TABLE_NAME}", table));
                for (JsonElement index : entity.getAsJsonArray("indices")) {
                    old.execSQL(index.getAsJsonObject().get("createSql").getAsString().replace("${TABLE_NAME}", table));
                }
            }
            old.execSQL("INSERT INTO History (`key`,revSort,revPlay,createTime,opening,ending,position,duration,speed,player,scale,cid)"
                    + " VALUES (?,0,0,100,0,0,37000,120000,1,-1,-1,1)", new Object[]{KEY});
            old.setVersion(29);
        }
        try (AppDatabase db = open()) {
            assertEquals(37000, db.getHistoryDao().find(1, KEY).getPosition());
            assertEquals(AppDatabase.VERSION, db.getOpenHelper().getReadableDatabase().getVersion());
        }
    }
}
