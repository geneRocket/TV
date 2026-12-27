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

    @Test public void blockedDirectDnsCanRecoverThroughHttpProxy() throws Exception {
        try (Server proxy = new Server(200)) {
            OkProxySelector selector = selector(proxy.port());
            ConnectionPool pool = new ConnectionPool();
            OkHttpClient client = client(selector, pool).newBuilder().dns(host -> {
                if ("media.test".equals(host)) throw new java.net.UnknownHostException(host);
                return java.util.Collections.singletonList(InetAddress.getByName("127.0.0.1"));
            }).build();
            Request request = new Request.Builder().url("http://media.test/movie").build();
            try (Response response = client.newCall(request).execute()) {
                assertEquals(200, response.code());
                assertTrue(selector.contains("media.test"));
            } finally {
                pool.evictAll();
            }
        }
    }

    @Test public void regionalDenialRetriesOnceAndLearnsWorkingProxy() throws Exception {
        for (int status : new int[]{403, 404, 451}) {
            try (Server direct = new Server(status); Server proxy = new Server(206)) {
                OkProxySelector selector = selector(proxy.port());
                assertEquals(206, get(selector, direct.port()));
                assertTrue(selector.contains("media.test"));
            }
        }
    }

    @Test public void proxyErrorsDoNotEstablishAWorkingRoute() throws Exception {
        for (int status : new int[]{403, 404, 407, 451, 500}) {
            try (Server direct = new Server(403); Server proxy = new Server(status)) {
                OkProxySelector selector = selector(proxy.port());
                assertEquals(status, get(selector, direct.port()));
                assertFalse(selector.contains("media.test"));
            }
        }
    }

    @Test public void unreachableProxyKeepsTheDirectStatus() throws Exception {
        int closed;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closed = probe.getLocalPort();
        }
        try (Server direct = new Server(404)) {
            OkProxySelector selector = selector(closed);
            assertEquals(404, get(selector, direct.port()));
            assertFalse(selector.contains("media.test"));
        }
    }

    @Test public void authenticationChallengeAndBadRequestStayDirect() throws Exception {
        for (int status : new int[]{400, 401}) {
            try (Server direct = new Server(status); Server proxy = new Server(200)) {
                OkProxySelector selector = selector(proxy.port());
                assertEquals(status, get(selector, direct.port()));
                assertFalse(selector.contains("media.test"));
            }
        }
    }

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

    @Test public void blockedRedirectTargetIsReachedThroughTheProxy() throws Exception {
        int closed;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            closed = probe.getLocalPort();
        }
        // The requested host answers both ways; only its redirect target needs the proxy.
        String location = "http://cdn.test:" + closed + "/movie";
        try (Server direct = new Server(200, location); Server proxy = new Server(200, location)) {
            OkProxySelector selector = selector(proxy.port());
            assertEquals(200, get(selector, direct.port()));
            assertTrue(selector.contains("cdn.test"));
            assertTrue(selector.contains("media.test"));
        }
    }

    private static int get(OkProxySelector selector, int port) throws IOException {
        return send(selector, port, new Request.Builder());
    }

    private static int send(OkProxySelector selector, int port, Request.Builder request) throws IOException {
        ConnectionPool pool = new ConnectionPool(5, 1, TimeUnit.MINUTES);
        OkHttpClient client = client(selector, pool);
        try (Response response = client.newCall(request.url("http://media.test:" + port + "/").build()).execute()) {
            return response.code();
        } finally {
            pool.evictAll();
        }
    }

    private static OkHttpClient client(OkProxySelector selector, ConnectionPool pool) {
        ProxyRequestInterceptor interceptor = new ProxyRequestInterceptor(selector, pool);
        return new OkHttpClient.Builder()
                .eventListener(interceptor)
                .addInterceptor(interceptor)
                .connectionPool(pool)
                .proxySelector(selector)
                .dns(host -> java.util.Collections.singletonList(InetAddress.getByName("127.0.0.1")))
                .build();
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
            this(code, null);
        }

        /** Requests for media.test are redirected when a location is given. */
        Server(int code, String location) throws IOException {
            start(() -> {
                while (!socket.isClosed()) {
                    try {
                        Socket client = socket.accept();
                        start(() -> serve(client, code, location));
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

        private static void serve(Socket client, int code, String location) {
            try (Socket connection = client) {
                BufferedReader in = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
                OutputStream out = connection.getOutputStream();
                String line;
                boolean redirect = false;
                while ((line = in.readLine()) != null) {
                    if (location != null && line.startsWith("Host: media.test")) redirect = true;
                    if (!line.isEmpty()) continue;
                    String status = redirect ? "302 Found\r\nLocation: " + location : code + " Test";
                    redirect = false;
                    out.write(("HTTP/1.1 " + status + "\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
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

    @Test public void gatewayFailureDoesNotReplayPostThroughProxy() throws Exception {
        try (Server direct = new Server(503); Server proxy = new Server(200)) {
            OkProxySelector selector = selector(proxy.port());
            assertEquals(503, send(selector, direct.port(),
                    new Request.Builder().post(okhttp3.RequestBody.create(new byte[0]))));
            assertFalse(selector.contains("media.test"));
        }
    }

    @Test public void systemProxyCannotCaptureLocalPlayback() {
        OkProxySelector selector = new OkProxySelector(new java.net.ProxySelector() {
            @Override public java.util.List<java.net.Proxy> select(URI uri) {
                return java.util.Collections.singletonList(new java.net.Proxy(java.net.Proxy.Type.HTTP,
                        InetSocketAddress.createUnresolved("proxy.invalid", 8080)));
            }
            @Override public void connectFailed(URI uri, java.net.SocketAddress address, IOException e) {}
        });
        for (String host : new String[]{"localhost", "localhost.", "127.0.0.1", "[::1]", "[0:0:0:0:0:0:0:1]"}) {
            assertEquals(java.util.Collections.singletonList(java.net.Proxy.NO_PROXY),
                    selector.select(URI.create("http://" + host + ":9978/")));
        }
        assertEquals(java.net.Proxy.Type.HTTP, selector.select(URI.create("https://example.org/")).get(0).type());
    }

    @Test public void cancellingOriginalCallCancelsItsProxyRetry() throws Exception {
        OkProxySelector selector = selector(8080);
        ProxyRequestInterceptor interceptor = new ProxyRequestInterceptor(selector, new ConnectionPool());
        java.util.concurrent.atomic.AtomicReference<okhttp3.Call> original = new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        OkHttpClient client = new OkHttpClient.Builder().eventListener(interceptor)
                .addInterceptor(interceptor)
                .addInterceptor(chain -> {
                    if (attempts.incrementAndGet() == 1) throw new IOException("direct route failed");
                    original.get().cancel();
                    assertTrue(chain.call().isCanceled());
                    throw new IOException("cancelled");
                }).build();
        original.set(client.newCall(new Request.Builder().url("https://media.test/movie").build()));
        org.junit.Assert.assertThrows(IOException.class, () -> original.get().execute());
        assertEquals(2, attempts.get());
        assertFalse(selector.contains("media.test"));
    }

    @Test public void learnedRouteSurvivesTheNextCallOnTheSameClient() throws Exception {
        try (Server direct = new Server(502); Server proxy = new Server(200)) {
            OkProxySelector selector = selector(proxy.port());
            ConnectionPool pool = new ConnectionPool();
            OkHttpClient client = client(selector, pool);
            Request request = new Request.Builder().url("http://media.test:" + direct.port() + "/").build();
            try {
                for (int i = 0; i < 3; i++) {
                    try (Response response = client.newCall(request).execute()) {
                        assertEquals("call " + i, 200, response.code());
                    }
                }
            } finally {
                pool.evictAll();
            }
        }
    }
}
