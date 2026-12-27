package com.github.catvod.net;

import com.github.catvod.bean.Doh;

import org.junit.Test;

import java.lang.reflect.Field;
import java.net.Authenticator;
import java.net.InetAddress;
import java.net.PasswordAuthentication;
import java.net.ProxySelector;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import okhttp3.Call;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class OkDnsTest {

    @Test public void clearingConfigurationKeepsPreviousClientDnsOverrides() throws Exception {
        String host = "config-reload.invalid";
        OkDns previous = OkHttp.resolver();
        previous.addAll(Collections.singletonList(host + "=127.0.0.1"));
        try {
            OkHttp.clearConfig();
            OkDns current = OkHttp.resolver();
            current.addAll(Collections.singletonList(host + "=127.0.0.2"));

            assertNotSame(previous, current);
            assertEquals(Dns.SYSTEM.lookup("127.0.0.1"), previous.lookup(host));
            assertEquals(Dns.SYSTEM.lookup("127.0.0.2"), current.lookup(host));
        } finally {
            OkHttp.clearConfig();
        }
    }

    @Test public void replacingConfigurationPinsExistingClientsAndUpdatesRetainedCallFactory() throws Exception {
        ProxySelector previousSystemSelector = ProxySelector.getDefault();
        String host = "config-reload.invalid";
        try {
            replacePolicy(endpoint(""), host, "127.0.0.1", "old.invalid");
            OkHttpClient previous = OkHttp.client(1_000);
            OkProxySelector previousSelector = (OkProxySelector) previous.proxySelector();
            List<OkHttpClient> clients = new ArrayList<>();
            Call.Factory calls = OkHttp.callFactory(client -> {
                clients.add(client);
                return client;
            });
            Request request = new Request.Builder().url("https://" + host).build();
            calls.newCall(request);
            ProxySelector platformSelector = ProxySelector.getDefault();

            replacePolicy(endpoint(""), host, "127.0.0.2", "new.invalid");
            calls.newCall(request);
            calls.newCall(request);

            assertEquals(2, clients.size());
            assertEquals(Dns.SYSTEM.lookup("127.0.0.1"), previous.dns().lookup(host));
            assertEquals(Dns.SYSTEM.lookup("127.0.0.2"), clients.get(1).dns().lookup(host));
            assertTrue(previousSelector.contains("old.invalid"));
            assertFalse(previousSelector.contains("new.invalid"));
            assertTrue(OkHttp.selector().contains("new.invalid"));
            assertFalse(OkHttp.selector().contains("old.invalid"));
            assertNotSame(previous.proxyAuthenticator(), OkHttp.client().proxyAuthenticator());
            assertNotSame(previous.networkInterceptors().get(0), OkHttp.client().networkInterceptors().get(0));
            assertSame(OkHttp.resolver(), OkHttp.noRedirect(1_000).dns());

            OkHttpClient current = OkHttp.client();
            RuntimeException failure = new IllegalStateException("failed to prepare DoH");
            try {
                replacePolicy(new Doh() {
                    @Override public String getUrl() { throw failure; }
                }, host, "127.0.0.3", "partial.invalid");
                fail("expected preparation to fail");
            } catch (IllegalStateException expected) {
                assertSame(failure, expected);
            }
            assertSame(current, OkHttp.client());
            assertSame(platformSelector, ProxySelector.getDefault());
            assertEquals(Dns.SYSTEM.lookup("127.0.0.2"), current.dns().lookup(host));
        } finally {
            OkHttp.clearConfig();
            ProxySelector.setDefault(previousSystemSelector);
            Authenticator.setDefault(null);
        }
    }

    @Test public void platformAuthenticationUsesTheCallScopeAndThenRestoresCurrentPolicy() throws Exception {
        OkProxySelector previous = new OkProxySelector();
        OkProxySelector current = new OkProxySelector();
        // The test runs on the JVM without Android's Uri parser.
        Field userInfo = OkProxySelector.class.getDeclaredField("proxyUserInfo");
        userInfo.setAccessible(true);
        Field route = OkProxySelector.class.getDeclaredField("proxy");
        route.setAccessible(true);
        java.net.Proxy socks = new java.net.Proxy(java.net.Proxy.Type.SOCKS,
                java.net.InetSocketAddress.createUnresolved(InetAddress.getLoopbackAddress().getHostAddress(), 1080));
        route.set(previous, socks);
        route.set(current, socks);
        userInfo.set(previous, "old:secret");
        userInfo.set(current, "new:secret");
        Authenticator.setDefault(OkProxySelector.systemAuthenticator(() -> current));
        try {
            OkHttpClient client = new OkHttpClient.Builder()
                    .addInterceptor(previous.scopeSystemAuthentication())
                    .addInterceptor(chain -> new Response.Builder().request(chain.request())
                            .protocol(Protocol.HTTP_1_1).code(200).message(systemProxyUser())
                            .body(ResponseBody.create(null, "")).build())
                    .build();
            Request request = new Request.Builder().url("http://127.0.0.1/").build();
            try (Response response = client.newCall(request).execute()) {
                assertEquals("old", response.message());
            }
            assertEquals("new", systemProxyUser());
            org.junit.Assert.assertNull(Authenticator.requestPasswordAuthentication(
                    InetAddress.getLoopbackAddress(), 1080, "http", "origin", "basic"));
            org.junit.Assert.assertNull(Authenticator.requestPasswordAuthentication(
                    InetAddress.getLoopbackAddress(), 1081, "SOCKS5", "different port", null));
            org.junit.Assert.assertNull(Authenticator.requestPasswordAuthentication(
                    "other.invalid", null, 1080, "SOCKS5", "different server", null));
        } finally {
            Authenticator.setDefault(null);
        }
    }

    @Test public void malformedEndpointFallsBackToSystemDnsAndKeepsHostOverrides() throws Exception {
        OkDns dns = new OkDns();
        dns.addAll(Collections.singletonList("stream.invalid=127.0.0.1"));
        dns.setDoh(endpoint("https://resolver.invalid/dns-query"));
        dns.setDoh(endpoint("not-a-url"));
        assertEquals(Dns.SYSTEM.lookup("127.0.0.1"), dns.lookup("stream.invalid"));
    }

    @Test public void literalHostOverridesWorkWithDohEnabled() throws Exception {
        OkDns dns = new OkDns();
        dns.addAll(Collections.singletonList("stream.invalid=127.0.0.1"));
        dns.setDoh(endpoint("https://127.0.0.1:1/dns-query"));
        assertEquals(Dns.SYSTEM.lookup("127.0.0.1"), dns.lookup("stream.invalid"));
    }

    private static Doh endpoint(String url) {
        return new Doh() {
            @Override public String getUrl() {
                return url;
            }
        };
    }

    private static void replacePolicy(Doh doh, String host, String address, String proxyHost) {
        OkHttp.replaceConfig("", doh, Collections.emptyList(), Collections.emptyList(),
                Collections.singletonList(host + "=" + address), Collections.singletonList(proxyHost));
    }

    private static String systemProxyUser() {
        PasswordAuthentication credentials = Authenticator.requestPasswordAuthentication(
                InetAddress.getLoopbackAddress(), 1080, "SOCKS5", "SOCKS authentication", null);
        return credentials.getUserName();
    }
}
