package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.bean.Result;

public interface PlaybackGateway {
    default Result resolve(String siteKey, String flag, String episodeUrl, java.util.function.Consumer<Result> select) throws Exception {
        return resolve(siteKey, flag, episodeUrl);
    }

    Result resolve(String siteKey, String flag, String episodeUrl) throws Exception;
}
