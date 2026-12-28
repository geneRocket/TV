package com.fongmi.chaquo;

import android.content.Context;

import com.chaquo.python.PyObject;
import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;
import com.github.catvod.utils.InterfaceCache;
import com.github.catvod.utils.Path;

public class Loader {

    private PyObject app;

    private void init(Context context) {
        if (!Python.isStarted()) Python.start(new AndroidPlatform(context));
        Python.getInstance().getModule("tv_proxy").callAttr("install");
        app = Python.getInstance().getModule("app");
        Python.getInstance().getModule("tv_extension").callAttr("install");
    }

    public Spider spider(Context context, String api) {
        return spider(context, "", api);
    }

    public Spider spider(Context context, String key, String api) {
        if (app == null) init(context);
        long ttl = InterfaceCache.ttl();
        String store = ttl == 0 ? null : InterfaceCache.directory("py").getAbsolutePath();
        PyObject obj = app.callAttr("spider", Path.py().getAbsolutePath(), api, key, store, ttl);
        return new Spider(app, obj, api);
    }
}
