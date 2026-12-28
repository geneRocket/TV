package com.github.catvod.utils;

import com.github.catvod.Init;

import java.io.File;

/** Persistent interface resources share the configuration cache setting. */
public final class InterfaceCache {
    private InterfaceCache() {}

    public static int option() {
        int value = Prefers.getInt("config_cache", 0);
        return value == 1 || value == 2 ? value : 0;
    }

    public static long ttl() {
        return option() * 12L * 3600 * 1000;
    }

    public static File root() {
        return new File(Init.context().getNoBackupFilesDir(), "interfaces");
    }

    public static synchronized File directory(String name) {
        File target = new File(root(), name);
        if (!target.exists()) {
            root().mkdirs();
            if (name.equals("jar") || name.equals("js")) new File(Path.cache(), name).renameTo(target);
            target.mkdirs();
        }
        return target;
    }

    public static boolean expired(File file, long ttl) {
        long age = System.currentTimeMillis() - file.lastModified();
        return age < 0 || age >= ttl;
    }
}
