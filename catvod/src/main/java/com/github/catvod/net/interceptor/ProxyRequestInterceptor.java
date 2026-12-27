package com.github.catvod.net.interceptor;

import androidx.annotation.NonNull;

import com.github.catvod.net.OkProxySelector;

import java.io.IOException;

import okhttp3.Call;
import okhttp3.Connection;
import okhttp3.ConnectionPool;
import okhttp3.EventListener;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

public class ProxyRequestInterceptor extends EventListener implements Interceptor {

    // Keep cancellation tied to the outer call, including while streaming the retry body.
    private static final class Retry {
        final Call call;
        Retry(Call call) { this.call = call; }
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
        if (retrying.get() != null || !selector.canLearn(host) || !canReplay(request)
                || !canReplay(chain.call().request())) return chain.proceed(request);
        try {
            Response response = chain.proceed(request);
            if (!shouldRetryWithProxy(response.code()) || chain.call().isCanceled()) return response;
            response.close();
        } catch (IOException e) {
            // A cancelled call says nothing about the route.
            if (chain.call().isCanceled()) throw e;
        }
        return retryWithProxy(chain.call(), host);
    }

    private static boolean canReplay(Request request) {
        return request.body() == null && ("GET".equals(request.method()) || "HEAD".equals(request.method()));
    }

    private Response retryWithProxy(Call original, String host) throws IOException {
        // A second proceed() can keep the direct connection attached to the call
        // even after pool eviction. A clone re-runs route selection with the same client.
        Call retry = original.clone();
        original.tag(Retry.class, () -> new Retry(retry));
        if (original.isCanceled()) throw new IOException("Canceled");
        boolean usable = false;
        selector.learn(host);
        retrying.set(true);
        try {
            pool.evictAll();
            Response response = retry.execute();
            usable = !retry.isCanceled() && response.isSuccessful();
            return response;
        } finally {
            retrying.remove();
            if (!usable) {
                selector.forget(host);
                pool.evictAll();
            }
        }
    }

    private boolean shouldRetryWithProxy(int code) {
        // Regional restrictions can be reported as Forbidden or Unavailable For Legal Reasons.
        return code == 403 || code == 451 || code == 502 || code == 503 || code == 504;
    }
}
