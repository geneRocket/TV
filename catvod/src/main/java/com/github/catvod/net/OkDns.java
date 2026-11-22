package com.github.catvod.net;

import androidx.annotation.NonNull;

import com.github.catvod.bean.Doh;
import com.github.catvod.utils.Util;
import com.google.common.net.InetAddresses;

import java.util.Collections;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import okhttp3.Dns;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.dnsoverhttps.DnsOverHttps;

public class OkDns implements Dns {

    private final ConcurrentHashMap<String, String> map;
    private volatile DohEndpoint endpoint;
    private volatile DnsOverHttps doh;

    public OkDns() {
        this.map = new ConcurrentHashMap<>();
    }

    public void setDoh(Doh item) {
        setDoh(item, null);
    }

    void setDoh(Doh item, OkProxySelector proxySelector) {
        HttpUrl url = HttpUrl.parse(item.getUrl());
        setDoh(url == null ? null : new DohEndpoint(url, item.getHosts()), proxySelector);
    }

    private void setDoh(DohEndpoint next, OkProxySelector proxySelector) {
        if (next == null) {
            endpoint = null;
            doh = null;
            return;
        }
        OkHttpClient.Builder client = new OkHttpClient.Builder();
        if (proxySelector != null) {
            client.proxySelector(proxySelector).addInterceptor(proxySelector.scopeSystemAuthentication());
            if (proxySelector.hasSocksProxy()) client.fastFallback(false);
        }
        doh = new DnsOverHttps.Builder().client(client.build()).url(next.url).bootstrapDnsHosts(next.hosts).build();
        endpoint = next;
    }

    OkDns withDoh(Doh item, OkProxySelector proxySelector) {
        OkDns next = copyHosts();
        next.setDoh(item, proxySelector);
        return next;
    }

    OkDns withProxy(OkProxySelector proxySelector) {
        OkDns next = copyHosts();
        next.setDoh(endpoint, proxySelector);
        return next;
    }

    private OkDns copyHosts() {
        OkDns next = new OkDns();
        next.map.putAll(map);
        return next;
    }

    public void clear() {
        map.clear();
        endpoint = null;
        doh = null;
    }

    public void addAll(List<String> hosts) {
        map.putAll(hosts.stream().filter(Objects::nonNull).map(host -> host.split("=", 2)).filter(splits -> splits.length == 2).collect(Collectors.toMap(s -> s[0].trim(), s -> s[1].trim(), (oldHost, newHost) -> newHost)));
    }

    private String get(String hostname) {
        String target = map.get(hostname);
        if (target != null) return target;
        for (Map.Entry<String, String> entry : map.entrySet()) if (Util.containOrMatch(hostname, entry.getKey())) return entry.getValue();
        return hostname;
    }

    @NonNull
    @Override
    public List<InetAddress> lookup(@NonNull String hostname) throws UnknownHostException {
        String target = get(hostname);
        if (InetAddresses.isInetAddress(target)) return Collections.singletonList(InetAddresses.forString(target));
        Dns resolver = doh;
        return (resolver != null ? resolver : Dns.SYSTEM).lookup(target);
    }

    private static final class DohEndpoint {
        final HttpUrl url;
        final List<InetAddress> hosts;

        DohEndpoint(HttpUrl url, List<InetAddress> hosts) {
            this.url = url;
            this.hosts = hosts;
        }
    }
}
