package com.github.catvod.net;

import androidx.collection.ArrayMap;

import com.fongmi.android.tv.utils.ConcurrencyBudget;
import com.github.catvod.bean.Doh;
import com.github.catvod.bean.Header;
import com.github.catvod.bean.Proxy;
import com.github.catvod.net.interceptor.AuthInterceptor;
import com.github.catvod.net.interceptor.ProxyRequestInterceptor;
import com.github.catvod.net.interceptor.RequestInterceptor;
import com.github.catvod.net.interceptor.ResponseInterceptor;

import java.io.IOException;
import java.net.Authenticator;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Dns;
import okhttp3.FormBody;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public class OkHttp {

    private static final ConcurrencyBudget BUDGET = ConcurrencyBudget.current();

    private static final int TIMEOUT = 30 * 1000;
    private static final int CACHE = 100 * 1024 * 1024;

    private final ProxySelector systemProxySelector = ProxySelector.getDefault();
    private volatile NetworkPolicy policy = new NetworkPolicy(systemProxySelector);
    private final Authenticator systemAuthenticator = OkProxySelector.systemAuthenticator(() -> policy.selector);
    private final ProxySelector processProxySelector = new ProxySelector() {
        @Override public List<java.net.Proxy> select(URI uri) {
            return policy.selector.select(uri);
        }

        @Override public void connectFailed(URI uri, SocketAddress address, IOException error) {
            policy.selector.connectFailed(uri, address, error);
        }
    };
    private volatile OkHttpClient client;
    private final Map<Integer, OkHttpClient> timeoutClients = new ConcurrentHashMap<>();
    private final Map<Integer, OkHttpClient> noRedirectClients = new ConcurrentHashMap<>();

    private static class Loader {
        static volatile OkHttp INSTANCE = new OkHttp();
    }

    public static OkHttp get() {
        return Loader.INSTANCE;
    }

    public static Dns dns() {
        // Spiders can retain this resolver across configuration changes.
        return host -> resolver().lookup(host);
    }

    public static OkDns resolver() {
        return get().policy.dns;
    }

    public void setDoh(Doh doh) {
        synchronized (OkHttp.class) {
            NetworkPolicy current = policy;
            publish(new NetworkPolicy(current.dns.withDoh(doh, current.selector), current.selector, current.authenticator,
                    current.requestInterceptor, current.responseInterceptor), false);
        }
    }

    public void setProxy(String proxy) {
        synchronized (OkHttp.class) {
            NetworkPolicy current = policy;
            OkProxySelector selector = current.selector.withProxy(proxy);
            publish(new NetworkPolicy(current.dns.withProxy(selector), selector, current.authenticator.withProxy(proxy),
                    current.requestInterceptor, current.responseInterceptor), true);
        }
    }

    public static OkProxySelector selector() {
        return get().policy.selector;
    }

    public static OkAuthenticator authenticator() {
        return get().policy.authenticator;
    }

    public static RequestInterceptor requestInterceptor() {
        return get().policy.requestInterceptor;
    }

    public static ResponseInterceptor responseInterceptor() {
        return get().policy.responseInterceptor;
    }

    public static synchronized void clearConfig() {
        OkHttp owner = get();
        owner.publish(new NetworkPolicy(owner.systemProxySelector), false);
    }

    public static synchronized void replaceConfig(String proxy, Doh doh, List<Header> headers,
                                                   List<Proxy> proxies, List<String> hosts, List<String> proxyHosts) {
        OkHttp owner = get();
        NetworkPolicy next = new NetworkPolicy(owner.systemProxySelector);
        List<Proxy> rules = new ArrayList<>(proxies.size());
        for (Proxy rule : proxies) rules.add(rule.copy());
        next.selector.configureProxy(proxy);
        next.selector.addAll(proxyHosts);
        next.selector.addProxyAll(rules);
        next.dns.setDoh(doh, next.selector);
        next.dns.addAll(hosts);
        next.authenticator.setProxy(proxy);
        next.authenticator.addAll(rules);
        next.responseInterceptor.addAll(headers);
        owner.publish(next, true);
    }

    private void publish(NetworkPolicy next, boolean setSystemProxy) {
        if (setSystemProxy) {
            Authenticator.setDefault(systemAuthenticator);
            ProxySelector.setDefault(processProxySelector);
        }
        policy = next;
        resetClient();
    }

    public static synchronized OkHttpClient client() {
        if (get().client != null) return get().client;
        return get().client = getBuilder().build();
    }

    /** Lets a retained consumer create each call with the current policy and its own client options. */
    public static Call.Factory callFactory(UnaryOperator<OkHttpClient> customize) {
        return new Call.Factory() {
            private OkHttpClient base;
            private OkHttpClient customized;

            @Override public synchronized Call newCall(Request request) {
                OkHttpClient current = client();
                if (base != current) {
                    customized = customize.apply(current);
                    base = current;
                }
                return customized.newCall(request);
            }
        };
    }

    public static synchronized OkHttpClient client(int timeout) {
        return get().timeoutClients.computeIfAbsent(timeout, value -> timedBuilder(value).build());
    }

    public static synchronized OkHttpClient noRedirect(int timeout) {
        return get().noRedirectClients.computeIfAbsent(timeout, value -> timedBuilder(value).followRedirects(false).followSslRedirects(false).build());
    }

    public static OkHttpClient client(boolean redirect, int timeout) {
        return redirect ? client(timeout) : noRedirect(timeout);
    }

    public static String string(String url) {
        return string(url, TIMEOUT);
    }

    public static String string(String url, int timeout) {
        try {
            if (!url.startsWith("http")) return "";
            try (Response response = newCall(client(timeout), url).execute()) {
                return response.body() == null ? "" : response.body().string();
            }
        } catch (Exception e) {
            e.printStackTrace();
            return "";
        }
    }

    public static String string(String url, Map<String, String> headers) {
        try {
            try (Response response = newCall(url, headers).execute()) {
                return response.body() == null ? "" : response.body().string();
            }
        } catch (Exception e) {
            e.printStackTrace();
            return "";
        }
    }

    public static Call newCall(String url) {
        return HttpCallScope.track(client().newCall(new Request.Builder().url(url).build()));
    }

    public static Call newCall(OkHttpClient client, String url) {
        return HttpCallScope.track(client.newCall(new Request.Builder().url(url).build()));
    }

    public static Call newCall(String url, Map<String, String> headers) {
        return HttpCallScope.track(client().newCall(new Request.Builder().url(url).headers(Headers.of(headers)).build()));
    }

    public static Call newCall(String url, Headers headers) {
        return HttpCallScope.track(client().newCall(new Request.Builder().url(url).headers(headers).build()));
    }

    public static Call newCall(String url, Headers headers, ArrayMap<String, String> params) {
        return HttpCallScope.track(client().newCall(new Request.Builder().url(buildUrl(url, params)).headers(headers).build()));
    }

    public static Call newCall(String url, Headers headers, RequestBody body) {
        return HttpCallScope.track(client().newCall(new Request.Builder().url(url).headers(headers).post(body).build()));
    }

    public static Call newCall(OkHttpClient client, String url, RequestBody body) {
        return HttpCallScope.track(client.newCall(new Request.Builder().url(url).post(body).build()));
    }

    public static FormBody toBody(ArrayMap<String, String> params) {
        FormBody.Builder body = new FormBody.Builder();
        for (Map.Entry<String, String> entry : params.entrySet()) body.add(entry.getKey(), entry.getValue());
        return body.build();
    }

    private static HttpUrl buildUrl(String url, ArrayMap<String, String> params) {
        HttpUrl.Builder builder = Objects.requireNonNull(HttpUrl.parse(url)).newBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) builder.addQueryParameter(entry.getKey(), entry.getValue());
        return builder.build();
    }

    private static OkHttpClient.Builder getBuilder() {
        // Clients, including their timeout/redirect variants, retain one complete policy.
        NetworkPolicy policy = get().policy;
        okhttp3.Dispatcher dispatcher = new okhttp3.Dispatcher();
        dispatcher.setMaxRequests(BUDGET.network);
        dispatcher.setMaxRequestsPerHost(BUDGET.networkPerHost);
        ConnectionPool pool = new ConnectionPool(BUDGET.idleConnections, 5, TimeUnit.MINUTES);
        ProxyRequestInterceptor proxyRetry = new ProxyRequestInterceptor(policy.selector, pool);
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .eventListener(proxyRetry)
                .addInterceptor(policy.selector.scopeSystemAuthentication())
                .addInterceptor(policy.requestInterceptor)
                .addInterceptor(new AuthInterceptor())
                .addInterceptor(new ExtensionCache())
                .addNetworkInterceptor(policy.responseInterceptor)
                .addInterceptor(proxyRetry)
                .connectTimeout(TIMEOUT, TimeUnit.MILLISECONDS)
                .readTimeout(TIMEOUT, TimeUnit.MILLISECONDS)
                .writeTimeout(TIMEOUT, TimeUnit.MILLISECONDS)
                .connectionPool(pool)
                .dispatcher(dispatcher)
                .dns(policy.dns)
                .hostnameVerifier((hostname, session) -> true)
                .followRedirects(true)
                .sslSocketFactory(new SSLCompat(), SSLCompat.TM);
        // Fast fallback connects on a worker, outside the call's SOCKS authentication scope.
        if (policy.selector.hasSocksProxy()) builder.fastFallback(false);
        builder.proxyAuthenticator(policy.authenticator);
        builder.proxySelector(policy.selector);
        return builder;
    }

    private static OkHttpClient.Builder timedBuilder(int timeout) {
        return client().newBuilder().connectTimeout(timeout, TimeUnit.MILLISECONDS).readTimeout(timeout, TimeUnit.MILLISECONDS).writeTimeout(timeout, TimeUnit.MILLISECONDS);
    }

    private void resetClient() {
        client = null;
        timeoutClients.clear();
        noRedirectClients.clear();
    }

    private static final class NetworkPolicy {
        final OkDns dns;
        final OkProxySelector selector;
        final OkAuthenticator authenticator;
        final RequestInterceptor requestInterceptor;
        final ResponseInterceptor responseInterceptor;

        NetworkPolicy(ProxySelector fallback) {
            this(new OkDns(), new OkProxySelector(fallback), new OkAuthenticator(),
                    new RequestInterceptor(), new ResponseInterceptor());
        }

        NetworkPolicy(OkDns dns, OkProxySelector selector, OkAuthenticator authenticator,
                      RequestInterceptor requestInterceptor, ResponseInterceptor responseInterceptor) {
            this.dns = dns;
            this.selector = selector;
            this.authenticator = authenticator;
            this.requestInterceptor = requestInterceptor;
            this.responseInterceptor = responseInterceptor;
        }
    }
}
