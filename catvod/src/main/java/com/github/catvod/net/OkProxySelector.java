package com.github.catvod.net;

import android.net.Uri;

import com.github.catvod.bean.Proxy;
import com.github.catvod.utils.Util;

import java.io.IOException;
import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import okhttp3.Interceptor;

public class OkProxySelector extends ProxySelector {

    private static final ThreadLocal<OkProxySelector> AUTHENTICATION_SCOPE = new ThreadLocal<>();

    private final Set<String> hosts;
    // Hosts that failed on a direct connection. Matched exactly, unlike the configured patterns.
    private final Set<String> learned;
    private final List<Proxy> proxyRules;
    private java.net.Proxy proxy;
    private String proxyUserInfo;
    private String socksUrl;
    private final ProxySelector system;

    public OkProxySelector() {
        this(ProxySelector.getDefault());
    }

    OkProxySelector(ProxySelector system) {
        this.hosts = new ConcurrentSkipListSet<>();
        this.learned = new ConcurrentSkipListSet<>();
        this.proxyRules = new CopyOnWriteArrayList<>();
        this.system = system;
    }

    public void addAll(List<String> hosts) {
        this.hosts.addAll(hosts);
    }

    public synchronized void addProxyAll(List<Proxy> items) {
        items.forEach(Proxy::init);
        proxyRules.addAll(items);
        proxyRules.sort(Proxy::compareTo);
    }

    public void add(String host) {
        this.hosts.add(host);
    }

    public void remove(String host) {
        this.hosts.remove(host);
    }

    public void learn(String host) {
        this.learned.add(host);
    }

    public void forget(String host) {
        this.learned.remove(host);
    }

    public boolean isLearned(String host) {
        return hasProxy() && host != null && learned.contains(host);
    }

    public boolean contains(String host) {
        if (host == null) return false;
        if (hosts.contains(host) || learned.contains(host)) return true;
        for (String h : hosts) if (Util.containOrMatch(host, h)) return true;
        return false;
    }

    public void clear() {
        this.hosts.clear();
        this.learned.clear();
        this.proxyRules.clear();
        this.proxy = null;
        this.proxyUserInfo = null;
        this.socksUrl = null;
        clearAuthenticator();
    }

    public boolean hasProxy() {
        return proxy != null && proxy != java.net.Proxy.NO_PROXY;
    }

    public boolean hasProxyRoutes() {
        return hasProxy() || proxyRules.stream().anyMatch(rule -> !rule.getProxies().isEmpty());
    }

    boolean hasSocksProxy() {
        return (hasProxy() && proxy.type() == java.net.Proxy.Type.SOCKS)
                || proxyRules.stream().flatMap(rule -> rule.getProxies().stream())
                .anyMatch(route -> route.type() == java.net.Proxy.Type.SOCKS);
    }

    public void setProxy(String proxy) {
        configureProxy(proxy);
        installSystemAuthenticator();
    }

    void configureProxy(String url) {
        Uri uri = url == null || url.isEmpty() ? null : Uri.parse(url);
        proxyUserInfo = uri == null ? null : uri.getUserInfo();
        proxy = uri == null ? java.net.Proxy.NO_PROXY : getProxy(uri);
        socksUrl = proxy.type() == java.net.Proxy.Type.SOCKS ? url : null;
    }

    // The Python adapter decides whether to try direct first using canLearn().
    // Preserve encoded credentials and respect the first valid explicit route.
    public String socksUrl(String host) {
        if (isLoopback(host)) return null;
        Proxy rule = matchingRule(host);
        if (rule == null) return socksUrl;
        for (String url : rule.getUrls()) {
            java.net.Proxy route = getProxy(Uri.parse(url));
            if (route != java.net.Proxy.NO_PROXY) return route.type() == java.net.Proxy.Type.SOCKS ? url : null;
        }
        return null;
    }

    OkProxySelector withProxy(String url) {
        OkProxySelector next = new OkProxySelector(system);
        next.hosts.addAll(hosts);
        next.learned.addAll(learned);
        next.proxyRules.addAll(proxyRules);
        next.configureProxy(url);
        return next;
    }

    void installSystemAuthenticator() {
        Authenticator.setDefault(systemAuthenticator(() -> this));
    }

    static Authenticator systemAuthenticator(Supplier<OkProxySelector> current) {
        return new Authenticator() {
            @Override protected PasswordAuthentication getPasswordAuthentication() {
                // This callback is process-wide, including unrelated HTTP authentication.
                if (!"SOCKS5".equalsIgnoreCase(getRequestingProtocol())) return null;
                OkProxySelector scoped = AUTHENTICATION_SCOPE.get();
                String host = getRequestingHost();
                if (host == null && getRequestingSite() != null) host = getRequestingSite().getHostAddress();
                return (scoped == null ? current.get() : scoped).getSystemCredentials(host, getRequestingPort());
            }
        };
    }

    Interceptor scopeSystemAuthentication() {
        return chain -> {
            // SOCKS handshakes use the process Authenticator rather than OkHttp's proxyAuthenticator.
            OkProxySelector previous = AUTHENTICATION_SCOPE.get();
            AUTHENTICATION_SCOPE.set(this);
            try {
                return chain.proceed(chain.request());
            } finally {
                if (previous == null) AUTHENTICATION_SCOPE.remove();
                else AUTHENTICATION_SCOPE.set(previous);
            }
        };
    }

    @Override
    public List<java.net.Proxy> select(URI uri) {
        // The app's own local server must stay reachable even under a catch-all rule.
        if (uri.getHost() == null) return fallback(uri);
        if (isLoopback(uri.getHost())) return Collections.singletonList(java.net.Proxy.NO_PROXY);
        Proxy rule = matchingRule(uri.getHost());
        if (rule != null) return rule.getProxies().isEmpty() ? fallback(uri) : rule.getProxies();
        if (hasProxy() && contains(uri.getHost())) return Collections.singletonList(proxy);
        return fallback(uri);
    }

    private Proxy matchingRule(String host) {
        for (Proxy item : proxyRules) {
            for (String pattern : item.getHosts()) if (Util.containOrMatch(host, pattern)) return item;
        }
        return null;
    }

    public boolean canLearn(String host) {
        return hasProxy() && !isLoopback(host) && !contains(host) && matchingRule(host) == null;
    }

    public static boolean isLoopback(String host) {
        if (host == null) return false;
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        return "localhost".equalsIgnoreCase(host) || "::1".equals(host) || "[::1]".equals(host)
                || "[0:0:0:0:0:0:0:1]".equals(host) || "0:0:0:0:0:0:0:1".equals(host)
                || host.matches("127(\\.\\d{1,3}){3}");
    }

    @Override
    public void connectFailed(URI uri, SocketAddress socketAddress, IOException e) {
        if (system != null) system.connectFailed(uri, socketAddress, e);
    }

    private List<java.net.Proxy> fallback(URI uri) {
        return system != null ? system.select(uri) : Collections.singletonList(java.net.Proxy.NO_PROXY);
    }

    private java.net.Proxy getProxy(Uri uri) {
        if (uri.getScheme() == null || uri.getHost() == null || uri.getPort() <= 0 || uri.getPort() > 65535) return java.net.Proxy.NO_PROXY;
        if (uri.getScheme().startsWith("http")) return new java.net.Proxy(java.net.Proxy.Type.HTTP, InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort()));
        if (uri.getScheme().startsWith("socks")) return new java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(uri.getHost(), uri.getPort()));
        return java.net.Proxy.NO_PROXY;
    }

    private PasswordAuthentication getSystemCredentials(String host, int port) {
        if (proxyUserInfo == null || proxy == null || proxy.type() != java.net.Proxy.Type.SOCKS) return null;
        InetSocketAddress endpoint = (InetSocketAddress) proxy.address();
        if (endpoint.getPort() != port || !endpoint.getHostString().equalsIgnoreCase(host)) return null;
        String[] auth = proxyUserInfo.split(":", 2);
        return auth.length < 2 ? null : new PasswordAuthentication(auth[0], auth[1].toCharArray());
    }

    private void clearAuthenticator() {
        Authenticator.setDefault(null);
    }
}
