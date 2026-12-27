package com.github.catvod.net.interceptor;

import androidx.annotation.NonNull;

import com.github.catvod.net.OkProxySelector;

import java.io.IOException;

import okhttp3.ConnectionPool;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;

public class ProxyRequestInterceptor implements Interceptor {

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
        if (!selector.hasProxy() || OkProxySelector.isLoopback(host) || selector.contains(host)) return chain.proceed(request);
        try {
            Response response = chain.proceed(request);
            if (!shouldRetryWithProxy(response.code())) return response;
            response.close();
        } catch (IOException e) {
            // A cancelled call says nothing about the route.
            if (chain.call().isCanceled()) throw e;
        }
        return retryWithProxy(chain, request, host);
    }

    private Response retryWithProxy(Chain chain, Request request, String host) throws IOException {
        boolean usable = false;
        selector.learn(host);
        // A pooled direct connection would be reused without consulting the proxy selector.
        pool.evictAll();
        try {
            Response response = chain.proceed(request);
            usable = !shouldRetryWithProxy(response.code());
            return response;
        } finally {
            if (!usable) {
                selector.forget(host);
                pool.evictAll();
            }
        }
    }

    private boolean shouldRetryWithProxy(int code) {
        return code == 502 || code == 503 || code == 504;
    }
}
