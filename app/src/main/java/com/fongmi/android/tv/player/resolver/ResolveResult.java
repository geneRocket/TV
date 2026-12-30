package com.fongmi.android.tv.player.resolver;

import com.fongmi.android.tv.bean.Result;
import com.fongmi.android.tv.player.session.PlaybackItem;

public final class ResolveResult {

    private final long requestId;
    private final Result result;
    private final PlaybackItem prepared;

    public ResolveResult(long requestId, Result result) {
        this(requestId, result, null);
    }

    ResolveResult(long requestId, Result result, PlaybackItem prepared) {
        this.prepared = prepared;
        if (requestId <= 0) throw new IllegalArgumentException("requestId must be positive");
        if (result == null) throw new IllegalArgumentException("result must not be null");
        this.requestId = requestId;
        this.result = result;
    }

    public long getRequestId() { return requestId; }

    public PlaybackItem getPrepared() { return prepared; }

    public Result getResult() { return result; }
}
