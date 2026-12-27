package com.github.catvod.net.interceptor;

import androidx.annotation.NonNull;

import com.github.catvod.net.OkProxySelector;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Call;
import okhttp3.Connection;
import okhttp3.ConnectionPool;
import okhttp3.EventListener;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

public class ProxyRequestInterceptor extends EventListener implements Interceptor {

    // Keep cancellation tied to the outer call, including while streaming the retry body.
    private static final class Retry {
        final Call call;
        Retry(Call call) { this.call = call; }
    }

    // The host the call is currently talking to, which redirects move away from the requested one.
    private static final class Seen {
        volatile String host;
    }

    @Override public void proxySelectStart(@NonNull Call call, @NonNull HttpUrl url) {
        Seen seen = call.tag(Seen.class);
        if (seen != null) seen.host = url.host();
    }

    @Override public void connectionAcquired(@NonNull Call call, @NonNull Connection connection) {
        Seen seen = call.tag(Seen.class);
        if (seen != null) seen.host = connection.route().address().url().host();
    }

    @Override public void canceled(@NonNull Call call) {
        Retry retry = call.tag(Retry.class);
        if (retry != null) retry.call.cancel();
    }

    @Override public void connectionReleased(@NonNull Call call, @NonNull Connection connection) {
        // The original direct socket can return to the idle pool after the retry
        // has succeeded. Otherwise the next segment can silently use it again.
        if (call.tag(Retry.class) != null) pool.evictAll();
    }

    private static final long MAX_DIRECT_BODY_BYTES = 64 * 1024;

    private final ThreadLocal<Boolean> retrying = new ThreadLocal<>();

    private final OkProxySelector selector;
    private final ConnectionPool pool;

    public ProxyRequestInterceptor(OkProxySelector selector, ConnectionPool pool) {
        this.selector = selector;
        this.pool = pool;
    }

    @NonNull
    @Override
    public Response intercept(@NonNull Chain chain) throws IOException {
        Request request = chain.request();
        String host = request.url().host();
        // Never replay a submission or override an explicit routing rule.
        if (retrying.get() != null || !(selector.canLearn(host) || selector.isLearned(host))
                || !canReplay(request) || !canReplay(chain.call().request())) return chain.proceed(request);
        Seen seen = chain.call().tag(Seen.class, Seen::new);
        Response direct = null;
        List<String> targets;
        try {
            Response response = chain.proceed(request);
            if (!shouldRetryWithProxy(response.code()) || chain.call().isCanceled()) return response;
            targets = targets(host, response.request().url().host());
            if (targets.isEmpty()) return response;
            // Keep the status, not the connection, in case the proxy cannot be reached.
            try {
                direct = response.newBuilder().body(response.peekBody(MAX_DIRECT_BODY_BYTES)).build();
            } finally {
                response.close();
            }
        } catch (IOException e) {
            // A cancelled call says nothing about the route.
            if (chain.call().isCanceled()) throw e;
            String failed = seen.host == null ? host : seen.host;
            targets = targets(host, failed);
            if (targets.isEmpty()) {
                // A learned route that stopped working must not stay pinned to the proxy.
                selector.forget(failed);
                throw e;
            }
        }
        try {
            return retryWithProxy(chain.call(), targets);
        } catch (IOException e) {
            // An unreachable proxy must not turn a missing file into a dead server.
            if (direct == null || chain.call().isCanceled()) throw e;
            return direct;
        }
    }

    /**
     * The requested host and the redirect target that failed, as far as they are not proxied yet.
     * Both move together because a redirect's token is often bound to the requester's address.
     */
    private List<String> targets(String requested, String failed) {
        List<String> targets = new ArrayList<>(2);
        if (selector.canLearn(failed)) targets.add(failed);
        if (!targets.isEmpty() && !requested.equals(failed) && selector.canLearn(requested)) targets.add(requested);
        return targets;
    }

    private static boolean canReplay(Request request) {
        return request.body() == null && ("GET".equals(request.method()) || "HEAD".equals(request.method()));
    }

    private Response retryWithProxy(Call original, List<String> hosts) throws IOException {
        // A second proceed() can keep the direct connection attached to the call
        // even after pool eviction. A clone re-runs route selection with the same client.
        Call retry = original.clone();
        original.tag(Retry.class, () -> new Retry(retry));
        if (original.isCanceled()) throw new IOException("Canceled");
        boolean usable = false;
        hosts.forEach(selector::learn);
        retrying.set(true);
        try {
            pool.evictAll();
            Response response = retry.execute();
            usable = !retry.isCanceled() && response.isSuccessful();
            return response;
        } finally {
            retrying.remove();
            if (!usable) {
                hosts.forEach(selector::forget);
                pool.evictAll();
            }
        }
    }

    public static boolean shouldRetryWithProxy(int code) {
        // Some providers mask regional restrictions with a 404 response.
        return code == 403 || code == 404 || code == 451 || code == 502 || code == 503 || code == 504;
    }
}
