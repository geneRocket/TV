package com.fongmi.android.tv.db;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import androidx.annotation.NonNull;
import androidx.room.Database;
import androidx.room.Room;
import androidx.room.RoomDatabase;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;

import com.fongmi.android.tv.App;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.bean.Config;
import com.fongmi.android.tv.repository.ConfigRepository;
import com.fongmi.android.tv.bean.Device;
import com.fongmi.android.tv.bean.Download;
import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.repository.HistoryRepository;
import com.fongmi.android.tv.bean.Keep;
import com.fongmi.android.tv.repository.KeepRepository;
import com.fongmi.android.tv.bean.Live;
import com.fongmi.android.tv.bean.Site;
import com.fongmi.android.tv.bean.Track;
import com.fongmi.android.tv.db.dao.ConfigDao;
import com.fongmi.android.tv.db.dao.DeviceDao;
import com.fongmi.android.tv.db.dao.DownloadDao;
import com.fongmi.android.tv.db.dao.HistoryDao;
import com.fongmi.android.tv.db.dao.KeepDao;
import com.fongmi.android.tv.db.dao.LiveDao;
import com.fongmi.android.tv.db.dao.SiteDao;
import com.fongmi.android.tv.db.dao.TrackDao;
import com.fongmi.android.tv.utils.FileUtil;
import com.fongmi.android.tv.utils.Util;
import com.github.catvod.utils.Path;
import com.github.catvod.utils.Prefers;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.UUID;

@Database(entities = {Keep.class, Site.class, Live.class, Track.class, Config.class, Device.class, History.class, Download.class}, version = AppDatabase.VERSION)
public abstract class AppDatabase extends RoomDatabase implements AutoCloseable {

    public static final int VERSION = 31;
    public static final String NAME = "tv";
    public static final String SYMBOL = "@@@";
    public static final String BACKUP_SUFFIX = "tv.backup";

    private static volatile AppDatabase instance;
    private static final Object BACKUP_LOCK = new Object();

    public static synchronized AppDatabase get() {
        if (instance == null) instance = create(App.get());
        return instance;
    }

    public static void reset() {
        // History writers acquire their write lock before AppDatabase.get().
        HistoryRepository.get().withWritesPaused(() -> {
            synchronized (AppDatabase.class) {
                AppDatabase database = instance;
                if (database != null && database.isOpen()) database.close();
                instance = null;
                ConfigRepository.get().clearMemoryCache();
                HistoryRepository.get().clearMemoryCache();
                KeepRepository.get().clearMemoryCache();
            }
        });
    }

    public static void backup() {
        if (Setting.getBackupMode() == 0) backup(new com.fongmi.android.tv.impl.Callback());
    }

    public static void backup(com.fongmi.android.tv.impl.Callback callback) {
        App.execute(() -> {
            synchronized (BACKUP_LOCK) {
                try {
                    File file = writeBackup();
                    App.post(() -> callback.success(file.getAbsolutePath()));
                } catch (Exception error) {
                    if (error instanceof InterruptedException) Thread.currentThread().interrupt();
                    com.fongmi.android.tv.utils.ThreadPools.log(error, "Database backup failed.");
                    App.post(() -> callback.error(error.getMessage()));
                }
            }
        });
    }

    private static File writeBackup() throws IOException, InterruptedException {
        File restore = prepareRestoreDirectory();
        if (restore == null) throw new IOException("Cannot stage backup");
        SupportSQLiteDatabase database = get().getOpenHelper().getWritableDatabase();
        boolean checkpointed = checkpoint(database);
        for (int retry = 0; !checkpointed && retry < 2; retry++) {
            Thread.sleep(100L * (retry + 1));
            checkpointed = checkpoint(database);
        }
        if (!checkpointed) throw new IOException("Database is busy; try backing up again");
        File file;
        database.beginTransaction();
        try {
            File db = App.get().getDatabasePath(NAME).getAbsoluteFile();
            File copy = new File(restore, db.getName());
            if (!db.isFile() || !Path.tryCopy(db, copy)) throw new IOException("Cannot copy database");
            // A writer may commit between the checkpoint and the backup transaction.
            File wal = App.get().getDatabasePath(NAME + "-wal").getAbsoluteFile();
            if (wal.exists() && !Path.tryCopy(wal, new File(restore, wal.getName()))) {
                throw new IOException("Cannot copy database log");
            }
            File prefs = new File(restore, NAME + "-pref");
            Prefers.backup(prefs);
            if (!Prefers.validateBackup(prefs)) throw new IOException("Cannot copy preferences");
            String time = Util.format(new SimpleDateFormat("yyyyMMddHHmm", Locale.getDefault()), copy.lastModified());
            file = new File(Path.tv(), time + "." + BACKUP_SUFFIX);
        } finally {
            database.endTransaction();
        }
        File archive = File.createTempFile("backup-", ".tmp", file.getParentFile());
        try {
            if (!FileUtil.zipFolder(restore, archive) || !archive.renameTo(file)) {
                throw new IOException("Cannot write backup archive");
            }
            return file;
        } finally {
            archive.delete();
        }
    }

    public static void restore(File file, com.fongmi.android.tv.impl.Callback callback) {
        App.execute(() -> {
            synchronized (BACKUP_LOCK) {
                File staging = null;
                try {
                    File restore = prepareRestoreDirectory();
                    if (restore == null || !FileUtil.extractZip(file, restore)) throw new IOException("Cannot extract backup");
                    File db = new File(restore, NAME);
                    if (!db.isFile()) throw new IOException("Backup database is missing");
                    File targetDb = App.get().getDatabasePath(db.getName()).getAbsoluteFile();
                    File wal = new File(restore, NAME + "-wal");
                    File pref = new File(restore, NAME + "-pref");
                    staging = new File(targetDb.getParentFile(), ".restore-" + UUID.randomUUID());
                    if (!staging.mkdir()) throw new IOException("Cannot stage backup");
                    File stagedDb = new File(staging, NAME);
                    File stagedPref = new File(staging, NAME + "-pref");
                    if (!Path.tryCopy(db, stagedDb)) throw new IOException("Cannot stage database");
                    if (wal.exists() && !Path.tryCopy(wal, new File(staging, NAME + "-wal"))) throw new IOException("Cannot stage database log");
                    boolean hasPreferences = pref.exists();
                    if (hasPreferences && (!Path.tryCopy(pref, stagedPref) || !Prefers.validateBackup(stagedPref))) throw new IOException("Invalid backup preferences");
                    validateRestore(stagedDb);
                    HistoryRepository.get().withWritesPaused(() -> {
                        synchronized (AppDatabase.class) {
                            reset();
                            try {
                                DatabaseFileSwap.install(stagedDb, targetDb, File::renameTo, () -> {
                                    if (hasPreferences) Prefers.restore(stagedPref);
                                });
                            } catch (IOException error) {
                                throw new UncheckedIOException(error);
                            }
                        }
                    });
                    App.post(callback::success);
                } catch (Exception error) {
                    com.fongmi.android.tv.utils.ThreadPools.log(error, "Database restore failed.");
                    App.post(() -> callback.error(error.getMessage()));
                } finally {
                    Path.clear(staging);
                }
            }
        });
    }

    private static File prepareRestoreDirectory() {
        File restore = Path.restore();
        Path.clear(restore);
        return restore.mkdirs() ? restore : null;
    }

    private static void validateRestore(File stagedDb) throws IOException {
        // SQLiteOpenHelper can delete a corrupt file and silently create an empty database.
        // Check the original bytes first, with corruption recovery explicitly disabled.
        try (SQLiteDatabase database = SQLiteDatabase.openDatabase(stagedDb.getAbsolutePath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ignored -> { throw new SQLiteException("Invalid backup database"); });
             Cursor cursor = database.rawQuery("PRAGMA quick_check", null)) {
            if (!cursor.moveToFirst() || !"ok".equals(cursor.getString(0))) throw new IOException("Invalid backup database");
        }
        AppDatabase candidate = builder(App.get(), stagedDb.getAbsolutePath()).build();
        try {
            SupportSQLiteDatabase database = candidate.getOpenHelper().getWritableDatabase();
            try (Cursor cursor = database.query("PRAGMA quick_check")) {
                if (!cursor.moveToFirst() || !"ok".equals(cursor.getString(0))) throw new IOException("Invalid backup database");
            }
            if (!checkpoint(database)) throw new IOException("Cannot checkpoint backup database");
        } finally {
            candidate.close();
        }
    }

    private static boolean checkpoint(SupportSQLiteDatabase database) {
        Cursor cursor = null;
        try {
            cursor = database.query("PRAGMA wal_checkpoint(TRUNCATE)");
            return cursor.moveToFirst() && cursor.getInt(0) == 0;
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    private static AppDatabase create(Context context) {
        return builder(context, NAME).fallbackToDestructiveMigration().build();
    }

    static RoomDatabase.Builder<AppDatabase> builder(Context context, String name) {
        return Room.databaseBuilder(context, AppDatabase.class, name)
                .addMigrations(MIGRATION_11_12)
                .addMigrations(MIGRATION_12_13)
                .addMigrations(MIGRATION_13_14)
                .addMigrations(MIGRATION_14_15)
                .addMigrations(MIGRATION_15_16)
                .addMigrations(MIGRATION_16_17)
                .addMigrations(MIGRATION_17_18)
                .addMigrations(MIGRATION_18_19)
                .addMigrations(MIGRATION_19_20)
                .addMigrations(MIGRATION_20_21)
                .addMigrations(MIGRATION_21_22)
                .addMigrations(MIGRATION_22_23)
                .addMigrations(MIGRATION_23_24)
                .addMigrations(MIGRATION_24_25)
                .addMigrations(MIGRATION_25_26)
                .addMigrations(MIGRATION_26_27)
                .addMigrations(MIGRATION_27_28)
                .addMigrations(MIGRATION_28_29)
                .addMigrations(MIGRATION_29_30)
                .addMigrations(MIGRATION_30_31)
                .allowMainThreadQueries();
    }

    public abstract KeepDao getKeepDao();

    public abstract SiteDao getSiteDao();

    public abstract LiveDao getLiveDao();

    public abstract TrackDao getTrackDao();

    public abstract ConfigDao getConfigDao();

    public abstract DeviceDao getDeviceDao();

    public abstract HistoryDao getHistoryDao();

    public abstract DownloadDao getDownloadDao();

    static final Migration MIGRATION_11_12 = new Migration(11, 12) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE Config ADD COLUMN type INTEGER DEFAULT 0 NOT NULL");
            database.execSQL("ALTER TABLE Config ADD COLUMN home TEXT DEFAULT NULL");
        }
    };

    static final Migration MIGRATION_12_13 = new Migration(12, 13) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE Keep ADD COLUMN type INTEGER DEFAULT 0 NOT NULL");
        }
    };

    static final Migration MIGRATION_13_14 = new Migration(13, 14) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("DROP INDEX IF EXISTS index_Config_url");
            database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_Config_url_type ON Config(url, type)");
        }
    };

    static final Migration MIGRATION_14_15 = new Migration(14, 15) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE History ADD COLUMN scale INTEGER DEFAULT -1 NOT NULL");
        }
    };

    static final Migration MIGRATION_15_16 = new Migration(15, 16) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE History ADD COLUMN speed REAL DEFAULT 1 NOT NULL");
            database.execSQL("ALTER TABLE History ADD COLUMN player INTEGER DEFAULT -1 NOT NULL");
        }
    };

    static final Migration MIGRATION_16_17 = new Migration(16, 17) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS `Track` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `type` INTEGER NOT NULL, `group` INTEGER NOT NULL, `track` INTEGER NOT NULL, `player` INTEGER NOT NULL, `key` TEXT, `name` TEXT, `selected` INTEGER NOT NULL)");
            database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_Track_key_player_type` ON `Track` (`key`, `player`, `type`)");
        }
    };

    static final Migration MIGRATION_17_18 = new Migration(17, 18) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE Config ADD COLUMN parse TEXT DEFAULT NULL");
        }
    };

    static final Migration MIGRATION_18_19 = new Migration(18, 19) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE Site ADD COLUMN changeable INTEGER DEFAULT 1");
        }
    };

    static final Migration MIGRATION_19_20 = new Migration(19, 20) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE Config ADD COLUMN name TEXT DEFAULT NULL");
        }
    };

    static final Migration MIGRATION_20_21 = new Migration(20, 21) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS `Device` (`id` INTEGER PRIMARY KEY AUTOINCREMENT, `uuid` TEXT, `name` TEXT, `ip` TEXT)");
            database.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_Device_uuid_name` ON `Device` (`uuid`, `name`)");
        }
    };

    static final Migration MIGRATION_21_22 = new Migration(21, 22) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE Device ADD COLUMN type INTEGER DEFAULT 0 NOT NULL");
        }
    };

    static final Migration MIGRATION_22_23 = new Migration(22, 23) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("UPDATE History SET player = 2 WHERE player = 0");
            if (Setting.getLivePlayer() == 0) Setting.putLivePlayer(2);
            if (Setting.getPlayer() == 0) Setting.putPlayer(2);
        }
    };

    static final Migration MIGRATION_23_24 = new Migration(23, 24) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE Track ADD COLUMN `adaptive` INTEGER NOT NULL DEFAULT 0");
        }
    };

    static final Migration MIGRATION_24_25 = new Migration(24, 25) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE Site ADD COLUMN recordable INTEGER DEFAULT 1");
        }
    };

    static final Migration MIGRATION_25_26 = new Migration(25, 26) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE Site_Backup (`key` TEXT NOT NULL, name TEXT, searchable INTEGER, changeable INTEGER, recordable INTEGER, PRIMARY KEY (`key`))");
            database.execSQL("INSERT INTO Site_Backup SELECT `key`, name, searchable, changeable, recordable FROM Site");
            database.execSQL("DROP TABLE Site");
            database.execSQL("ALTER TABLE Site_Backup RENAME to Site");
        }
    };

    static final Migration MIGRATION_26_27 = new Migration(26, 27) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE IF NOT EXISTS `Live` (`name` TEXT NOT NULL, `boot` INTEGER NOT NULL, `pass` INTEGER NOT NULL, PRIMARY KEY(`name`))");
        }
    };

    static final Migration MIGRATION_27_28 = new Migration(27, 28) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            Prefers.remove("danmu_size");
        }
    };

    static final Migration MIGRATION_28_29 = new Migration(28, 29) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE Site_Backup (`key` TEXT NOT NULL, searchable INTEGER, changeable INTEGER, PRIMARY KEY (`key`))");
            database.execSQL("INSERT INTO Site_Backup SELECT `key`, searchable, changeable FROM Site");
            database.execSQL("DROP TABLE Site");
            database.execSQL("ALTER TABLE Site_Backup RENAME to Site");
        }
    };

    static final Migration MIGRATION_29_30 = new Migration(29, 30) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("ALTER TABLE Config ADD COLUMN logo TEXT DEFAULT NULL");
        }
    };

    static final Migration MIGRATION_30_31 = new Migration(30, 31) {
        @Override
        public void migrate(@NonNull SupportSQLiteDatabase database) {
            database.execSQL("CREATE TABLE Download (`id` TEXT NOT NULL, vodPic TEXT, vodName TEXT, url TEXT, header TEXT, createTime INTEGER NOT NULL, PRIMARY KEY (`id`))");
        }
    };

}
