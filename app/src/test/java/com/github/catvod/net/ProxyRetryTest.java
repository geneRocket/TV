package com.github.catvod.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.github.catvod.net.interceptor.ProxyRequestInterceptor;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import okhttp3.ConnectionPool;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

public class ProxyRetryTest {

    @Test
    public void gatewayErrorIsRetriedThroughProxyInsteadOfThePooledConnection() throws Exception {
        try (Server direct = new Server(502); Server proxy = new Server(200)) {
            OkProxySelector selector = selector(proxy.port());
            assertEquals(200, get(selector, direct.port()));
            assertTrue(selector.contains("media.test"));
            // Learned hosts are exact: a longer name is a different host.
            assertFalse(selector.contains("othermedia.test"));
        }
    }

    @Test
    public void hostIsForgottenWhenTheProxyFailsToo() throws Exception {
        try (Server direct = new Server(502); Server proxy = new Server(503)) {
            OkProxySelector selector = selector(proxy.port());
            assertEquals(503, get(selector, direct.port()));
            assertFalse(selector.contains("media.test"));
        }
    }

    @Test
    public void loopbackNeverUsesAProxy() throws Exception {
        OkProxySelector selector = selector(9);
        selector.learn("localhost");
        for (String url : new String[]{"http://localhost:9978/", "http://127.0.0.1:9978/", "http://[::1]:9978/"}) {
            for (java.net.Proxy route : selector.select(URI.create(url))) {
                assertEquals(java.net.Proxy.Type.DIRECT, route.type());
            }
        }
    }

    private static int get(OkProxySelector selector, int port) throws IOException {
        ConnectionPool pool = new ConnectionPool(5, 1, TimeUnit.MINUTES);
        OkHttpClient client = new OkHttpClient.Builder()
                .addInterceptor(new ProxyRequestInterceptor(selector, pool))
                .connectionPool(pool)
                .proxySelector(selector)
                .dns(host -> java.util.Collections.singletonList(InetAddress.getByName("127.0.0.1")))
                .build();
        try (Response response = client.newCall(new Request.Builder().url("http://media.test:" + port + "/").build()).execute()) {
            return response.code();
        } finally {
            pool.evictAll();
        }
    }

    private static OkProxySelector selector(int proxyPort) throws Exception {
        OkProxySelector selector = new OkProxySelector(null);
        Field field = OkProxySelector.class.getDeclaredField("proxy");
        field.setAccessible(true);
        field.set(selector, new java.net.Proxy(java.net.Proxy.Type.HTTP,
                InetSocketAddress.createUnresolved("127.0.0.1", proxyPort)));
        return selector;
    }

    /** Keep-alive server that answers every request with one status. */
    private static final class Server implements AutoCloseable {
        private final ServerSocket socket = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));

        Server(int code) throws IOException {
            start(() -> {
                while (!socket.isClosed()) {
                    try {
                        Socket client = socket.accept();
                        start(() -> serve(client, code));
                    } catch (IOException ignored) {
                    }
                }
            });
        }

        int port() {
            return socket.getLocalPort();
        }

        private static void start(Runnable task) {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            thread.start();
        }

        private static void serve(Socket client, int code) {
            try (Socket connection = client) {
                BufferedReader in = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
                OutputStream out = connection.getOutputStream();
                String line;
                while ((line = in.readLine()) != null) {
                    if (!line.isEmpty()) continue;
                    out.write(("HTTP/1.1 " + code + " Test\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                }
            } catch (IOException ignored) {
            }
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
