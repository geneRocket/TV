package com.fongmi.android.tv;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.os.HandlerCompat;

import com.android.cast.dlna.dmc.DLNACastManager;
import com.fongmi.android.tv.api.config.ConfigNetworkService;
import com.fongmi.android.tv.api.config.LiveConfig;
import com.fongmi.android.tv.server.Server;
import com.fongmi.android.tv.ui.activity.CrashActivity;
import com.fongmi.android.tv.utils.ActivityManager;
import com.fongmi.android.tv.utils.LanguageUtil;
import com.fongmi.android.tv.utils.Notify;
import com.fongmi.android.tv.utils.ThreadPools;
import com.github.catvod.Init;
import com.google.gson.Gson;
import com.orhanobut.logger.AndroidLogAdapter;
import com.orhanobut.logger.LogAdapter;
import com.orhanobut.logger.Logger;
import com.orhanobut.logger.PrettyFormatStrategy;

import cat.ereza.customactivityoncrash.config.CaocConfig;

public class App extends Application {

    private final Handler handler;
    private static volatile App instance;
    private final Gson gson;
    private volatile boolean hook;

    public App() {
        instance = this;
        handler = HandlerCompat.createAsync(Looper.getMainLooper());
        gson = new Gson();
    }

    public static App get() {
        return instance;
    }

    public static Gson gson() {
        return get().gson;
    }

    public static Activity activity() {
        return ActivityManager.get().getActivity();
    }

    public static void execute(Runnable runnable) {
        Runnable guarded = () -> {
            try {
                runnable.run();
            } catch (Throwable e) {
                ThreadPools.log(e, "App background task failed.");
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            }
        };
        ThreadPools.executeGeneral(guarded);
    }

    public static void post(Runnable runnable) {
        get().handler.post(runnable);
    }

    public static void post(Runnable runnable, long delayMillis) {
        get().handler.removeCallbacks(runnable);
        if (delayMillis >= 0) get().handler.postDelayed(runnable, delayMillis);
    }

    public static void removeCallbacks(Runnable runnable) {
        get().handler.removeCallbacks(runnable);
    }

    public static void removeCallbacks(Runnable... runnable) {
        for (Runnable r : runnable) get().handler.removeCallbacks(r);
    }

    public void setHook(boolean hook) {
        this.hook = hook;
    }

    private LogAdapter getLogAdapter() {
        return new AndroidLogAdapter(PrettyFormatStrategy.newBuilder().methodCount(0).showThreadInfo(false).tag("").build()) {
            @Override
            public boolean isLoggable(int priority, String tag) {
                return true;
            }
        };
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        Init.set(base);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        execute(() -> {
            System.setProperty("org.fourthline.cling.network.useJNA", "false");
            System.setProperty("org.fourthline.cling.network.useMultiCastLock", "true");
            System.setProperty("org.fourthline.cling.transport.impl.FixedAndroidLogHandler", "true");
            System.setProperty("cling.stream.client.impl", "org.fourthline.cling.transport.impl.jetty.StreamClientImpl");
            System.setProperty("cling.stream.server.impl", "org.fourthline.cling.transport.impl.jetty.StreamServerImpl");
            Server.get().start();
            DLNACastManager.INSTANCE.bindCastService(this);
            com.fongmi.android.tv.player.SourceHealthRegistry.get().importSnapshotJson(Setting.getSourceHealthJson());
        });
        Notify.createChannel();
        LanguageUtil.init(this);
        ActivityManager.get().init(this);
        if (BuildConfig.DEBUG) Logger.addLogAdapter(getLogAdapter());
        ConfigNetworkService.refresh();
        CaocConfig.Builder.create().backgroundMode(CaocConfig.BACKGROUND_MODE_SILENT).errorActivity(CrashActivity.class).apply();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            execute(() -> Setting.putSourceHealthJson(com.fongmi.android.tv.player.SourceHealthRegistry.get().exportSnapshotJson()));
        }
    }

    @Override
    public PackageManager getPackageManager() {
        if (!hook) return getBaseContext().getPackageManager();
        return LiveConfig.get().getHome().getCore();
    }

    @Override
    public String getPackageName() {
        if (!hook) return getBaseContext().getPackageName();
        return LiveConfig.get().getHome().getCore().getPkg();
    }
}
