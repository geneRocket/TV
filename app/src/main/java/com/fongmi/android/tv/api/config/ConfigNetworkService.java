package com.fongmi.android.tv.api.config;

import com.fongmi.android.tv.Setting;
import com.github.catvod.bean.Doh;
import com.github.catvod.net.OkHttp;

import java.util.ArrayList;
import java.util.List;

/** Applies the combined network policy; config parsers never mutate the HTTP client. */
public final class ConfigNetworkService {
    private ConfigNetworkService() {}
    public static synchronized void refresh() {
        ConfigRuntime.Snapshot snapshot = ConfigRuntime.snapshot();
        VodConfig vod = snapshot.vod;
        LiveConfig live = snapshot.live;
        OkHttp.replaceConfig(Setting.getProxy(), Doh.objectFrom(Setting.getDoh()),
                combine(vod.getHeaders(), live.getHeaders()), combine(vod.getProxy(), live.getProxy()),
                combine(vod.getHosts(), live.getHosts()), combine(vod.getRuleHosts(), live.getRuleHosts()));
    }

    private static <T> List<T> combine(List<T> vod, List<T> live) {
        List<T> rules = new ArrayList<>(vod.size() + live.size());
        rules.addAll(vod);
        rules.addAll(live);
        return rules;
    }
}
