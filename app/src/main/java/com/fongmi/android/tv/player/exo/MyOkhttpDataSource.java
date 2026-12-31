package  com.fongmi.android.tv.player.exo;
/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import static androidx.media3.common.util.Util.castNonNull;
import static java.lang.Math.min;

import android.net.Uri;
import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.MediaLibraryInfo;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.Assertions;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.common.util.Util;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSourceException;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.HttpUtil;
import androidx.media3.datasource.TransferListener;
import com.fongmi.android.tv.Setting;
import com.fongmi.android.tv.utils.M3u8AdFilter;
import com.google.common.base.Predicate;
import com.google.common.io.ByteStreams;
import com.google.common.net.HttpHeaders;
import com.google.common.util.concurrent.SettableFuture;
import com.google.errorprone.annotations.CanIgnoreReturnValue;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.SequenceInputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import okhttp3.CacheControl;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * An {@link HttpDataSource} that delegates to Square's {@link Call.Factory}.
 *
 * <p>Note: HTTP request headers will be set using all parameters passed via (in order of decreasing
 * priority) the {@code dataSpec}, {@link #setRequestProperty} and the default parameters used to
 * construct the instance.
 */
public class MyOkhttpDataSource extends BaseDataSource implements HttpDataSource {

    private static final int MAX_ERROR_BODY_BYTES = 64 * 1024;

    static {
        MediaLibraryInfo.registerModule("media3.datasource.okhttp");
    }
    /** {@link DataSource.Factory} for {@link com.fongmi.android.tv.player.exo.MyOkhttpDataSource} instances. */
    public static final class Factory implements HttpDataSource.Factory {

        private final RequestProperties defaultRequestProperties;
        private final Call.Factory callFactory;

        @Nullable private String userAgent;
        @Nullable private TransferListener transferListener;
        @Nullable private CacheControl cacheControl;
        @Nullable private Predicate<String> contentTypePredicate;

        /**
         * Creates an instance.
         *
         * @param callFactory A {@link Call.Factory} (typically an {@link OkHttpClient}) for use by the
         *     sources created by the factory.
         */
        public Factory(Call.Factory callFactory) {
            this.callFactory = callFactory;
            defaultRequestProperties = new RequestProperties();
        }

        @CanIgnoreReturnValue
        @UnstableApi
        @Override
        public final com.fongmi.android.tv.player.exo.MyOkhttpDataSource.Factory setDefaultRequestProperties(Map<String, String> defaultRequestProperties) {
            this.defaultRequestProperties.clearAndSet(defaultRequestProperties);
            return this;
        }

        /**
         * Sets the user agent that will be used.
         *
         * <p>The default is {@code null}, which causes the default user agent of the underlying {@link
         * OkHttpClient} to be used.
         *
         * @param userAgent The user agent that will be used, or {@code null} to use the default user
         *     agent of the underlying {@link OkHttpClient}.
         * @return This factory.
         */
        @CanIgnoreReturnValue
        @UnstableApi
        public com.fongmi.android.tv.player.exo.MyOkhttpDataSource.Factory setUserAgent(@Nullable String userAgent) {
            this.userAgent = userAgent;
            return this;
        }

        /**
         * Sets the {@link CacheControl} that will be used.
         *
         * <p>The default is {@code null}.
         *
         * @param cacheControl The cache control that will be used.
         * @return This factory.
         */
        @CanIgnoreReturnValue
        @UnstableApi
        public com.fongmi.android.tv.player.exo.MyOkhttpDataSource.Factory setCacheControl(@Nullable CacheControl cacheControl) {
            this.cacheControl = cacheControl;
            return this;
        }

        /**
         * Sets a content type {@link Predicate}. If a content type is rejected by the predicate then a
         * {@link HttpDataSource.InvalidContentTypeException} is thrown from {@link
         * com.fongmi.android.tv.player.exo.MyOkhttpDataSource#open(DataSpec)}.
         *
         * <p>The default is {@code null}.
         *
         * @param contentTypePredicate The content type {@link Predicate}, or {@code null} to clear a
         *     predicate that was previously set.
         * @return This factory.
         */
        @CanIgnoreReturnValue
        @UnstableApi
        public com.fongmi.android.tv.player.exo.MyOkhttpDataSource.Factory setContentTypePredicate(@Nullable Predicate<String> contentTypePredicate) {
            this.contentTypePredicate = contentTypePredicate;
            return this;
        }

        /**
         * Sets the {@link TransferListener} that will be used.
         *
         * <p>The default is {@code null}.
         *
         * <p>See {@link DataSource#addTransferListener(TransferListener)}.
         *
         * @param transferListener The listener that will be used.
         * @return This factory.
         */
        @CanIgnoreReturnValue
        @UnstableApi
        public com.fongmi.android.tv.player.exo.MyOkhttpDataSource.Factory setTransferListener(@Nullable TransferListener transferListener) {
            this.transferListener = transferListener;
            return this;
        }

        @UnstableApi
        @Override
        public com.fongmi.android.tv.player.exo.MyOkhttpDataSource createDataSource() {
            com.fongmi.android.tv.player.exo.MyOkhttpDataSource dataSource =
                    new com.fongmi.android.tv.player.exo.MyOkhttpDataSource(
                            callFactory, userAgent, cacheControl, defaultRequestProperties, contentTypePredicate);
            if (transferListener != null) {
                dataSource.addTransferListener(transferListener);
            }
            return dataSource;
        }
    }

    private final Call.Factory callFactory;
    private final RequestProperties requestProperties;

    @Nullable private final String userAgent;
    @Nullable private final CacheControl cacheControl;
    @Nullable private final RequestProperties defaultRequestProperties;
    @Nullable private final Predicate<String> contentTypePredicate;

    @Nullable private DataSpec dataSpec;
    @Nullable private Response response;
    @Nullable private InputStream responseByteStream;
    @Nullable private volatile Call activeCall;
    private boolean connectionEstablished;
    private long bytesToRead;
    private long bytesRead;

    private MyOkhttpDataSource(
            Call.Factory callFactory,
            @Nullable String userAgent,
            @Nullable CacheControl cacheControl,
            @Nullable RequestProperties defaultRequestProperties,
            @Nullable Predicate<String> contentTypePredicate) {
        super(/* isNetwork= */ true);
        this.callFactory = Assertions.checkNotNull(callFactory);
        this.userAgent = userAgent;
        this.cacheControl = cacheControl;
        this.defaultRequestProperties = defaultRequestProperties;
        this.contentTypePredicate = contentTypePredicate;
        this.requestProperties = new RequestProperties();
    }

    @UnstableApi
    @Override
    @Nullable
    public Uri getUri() {
        if (response != null) {
            return Uri.parse(response.request().url().toString());
        } else if (dataSpec != null) {
            return dataSpec.uri;
        } else {
            return null;
        }
    }

    @UnstableApi
    @Override
    public int getResponseCode() {
        return response == null ? -1 : response.code();
    }

    @UnstableApi
    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return response == null ? Collections.emptyMap() : response.headers().toMultimap();
    }

    @UnstableApi
    @Override
    public void setRequestProperty(String name, String value) {
        Assertions.checkNotNull(name);
        Assertions.checkNotNull(value);
        requestProperties.set(name, value);
    }

    @UnstableApi
    @Override
    public void clearRequestProperty(String name) {
        Assertions.checkNotNull(name);
        requestProperties.remove(name);
    }

    @UnstableApi
    @Override
    public void clearAllRequestProperties() {
        requestProperties.clear();
    }

    @UnstableApi
    @Override
    public long open(DataSpec dataSpec) throws HttpDataSourceException {
        this.dataSpec = dataSpec;
        bytesRead = 0;
        bytesToRead = 0;
        transferInitializing(dataSpec);

        Request request = makeRequest(dataSpec);
        Response response;
        ResponseBody responseBody;
        Call call = callFactory.newCall(request);
        activeCall = call;
        try {
            long started = System.nanoTime();
            this.response = executeCall(call);
            com.fongmi.android.tv.player.vod.PlaybackMetrics.httpResponse(System.nanoTime() - started);
            response = this.response;
            responseBody = response.body();
            if (responseBody == null) {
                closeConnectionQuietly();
                throw new HttpDataSourceException(
                        "Response body is null",
                        dataSpec,
                        PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
                        HttpDataSourceException.TYPE_OPEN);
            }
            responseByteStream = responseBody.byteStream();
        } catch (IOException e) {
            closeConnectionQuietly();
            throw HttpDataSourceException.createForIOException(
                    e, dataSpec, HttpDataSourceException.TYPE_OPEN);
        } finally {
            if (activeCall == call && !(dataSpec.customData instanceof DetectingMediaSource.Probe)) activeCall = null;
        }

        int responseCode = response.code();

        // Check for a valid response code.
        if (!response.isSuccessful()) {
            if (responseCode == 416) {
                long documentSize =
                        HttpUtil.getDocumentSize(response.headers().get(HttpHeaders.CONTENT_RANGE));
                if (dataSpec.position == documentSize) {
                    connectionEstablished = true;
                    transferStarted(dataSpec);
                    return dataSpec.length != C.LENGTH_UNSET ? dataSpec.length : 0;
                }
            }

            byte[] errorResponseBody;
            try {
                errorResponseBody = ByteStreams.toByteArray(ByteStreams.limit(
                        Assertions.checkNotNull(responseByteStream), MAX_ERROR_BODY_BYTES));
            } catch (IOException e) {
                errorResponseBody = Util.EMPTY_BYTE_ARRAY;
            }
            Map<String, List<String>> headers = response.headers().toMultimap();
            closeConnectionQuietly();
            @Nullable
            IOException cause =
                    responseCode == 416
                            ? new DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
                            : null;
            throw new InvalidResponseCodeException(
                    responseCode, response.message(), cause, headers, dataSpec, errorResponseBody);
        }

        // Check for a valid content type.
        @Nullable MediaType mediaType = responseBody.contentType();
        String contentType = mediaType != null ? mediaType.toString() : "";
        if (contentTypePredicate != null && !contentTypePredicate.apply(contentType)) {
            closeConnectionQuietly();
            throw new InvalidContentTypeException(contentType, dataSpec);
        }

        String finalUrl = response.request().url().toString();
        // An extensionless playlist probed with "bytes=0-" comes back as a 206 holding the whole file.
        boolean whole = responseCode == 200 || (responseCode == 206
                && dataSpec.customData instanceof DetectingMediaSource.Probe
                && isWholeRange(response.header(HttpHeaders.CONTENT_RANGE)));
        if (whole && shouldFilterM3u8(dataSpec, contentType, finalUrl)) {
            byte[] bodyBytes;
            try {
                // A probe can also open an arbitrarily large progressive file with a misleading URL.
                if (dataSpec.customData instanceof DetectingMediaSource.Probe
                        && !response.peekBody(10).string().trim().startsWith("#EXTM3U")) {
                    bodyBytes = null;
                } else {
                    bodyBytes = readM3u8ForFilter(castNonNull(responseByteStream));
                }
            } catch (IOException e) {
                closeConnectionQuietly();
                throw HttpDataSourceException.createForIOException(
                        e, dataSpec, HttpDataSourceException.TYPE_OPEN);
            }
            if (bodyBytes != null) {
                byte[] filtered = filterM3u8Safely(bodyBytes, finalUrl);
                if (filtered == bodyBytes) {
                    // Filtering consumed the response stream, so release the body and replay the buffered playlist.
                    responseBody.close();
                    responseByteStream = new ByteArrayInputStream(bodyBytes);
                } else {
                    responseBody.close();
                    responseBody = ResponseBody.create(mediaType, filtered);
                    responseByteStream = responseBody.byteStream();
                    this.response = response.newBuilder()
                            .header(HttpHeaders.CONTENT_LENGTH, String.valueOf(filtered.length))
                            .body(responseBody)
                            .build();
                    response = this.response;
                }
            }
        }

        // If we requested a range starting from a non-zero position and received a 200 rather than a
        // 206, then the server does not support partial requests. We'll need to manually skip to the
        // requested position.
        long bytesToSkip = skipOffset(responseCode, dataSpec.position);

        // Determine the length of the data to be read, after skipping.
        if (dataSpec.length != C.LENGTH_UNSET) {
            bytesToRead = dataSpec.length;
        } else {
            long contentLength = responseBody.contentLength();
            bytesToRead = contentLength != -1 ? (contentLength - bytesToSkip) : C.LENGTH_UNSET;
        }

        connectionEstablished = true;
        transferStarted(dataSpec);

        try {
            skipFully(bytesToSkip, dataSpec);
        } catch (HttpDataSourceException e) {
            closeConnectionQuietly();
            throw e;
        }

        return bytesToRead;
    }

    private boolean shouldFilterM3u8(DataSpec dataSpec, String contentType, String finalUrl) {
        if (!Setting.isRemoveAd()) return false;
        if (dataSpec.position != 0) return false;
        if (dataSpec.length != C.LENGTH_UNSET) return false;
        if (dataSpec.customData instanceof DetectingMediaSource.Probe) return true;
        if (M3u8AdFilter.isLikelyM3u8(contentType, finalUrl)) return true;
        // Playlist loads allow gzip and media segments do not. This catches extensionless
        // playlists served with a generic type; the filter leaves non-playlists untouched.
        String type = contentType.toLowerCase(java.util.Locale.US);
        return dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP) && !type.startsWith("video/") && !type.startsWith("audio/");
    }

    @Nullable
    private byte[] readM3u8ForFilter(InputStream input) throws IOException {
        com.fongmi.android.tv.utils.M3u8StreamReader.Result result = com.fongmi.android.tv.utils.M3u8StreamReader.read(input);
        if (result.exceeded()) {
            responseByteStream = result.replayStream;
            return null;
        }
        return result.bytes;
    }

    private byte[] filterM3u8Safely(byte[] body, String url) {
        try {
            return M3u8AdFilter.filterMinorHost(body, url);
        } catch (RuntimeException ignored) {
            return body;
        }
    }

    @UnstableApi
    @Override
    public int read(byte[] buffer, int offset, int length) throws HttpDataSourceException {
        try {
            return readInternal(buffer, offset, length);
        } catch (IOException e) {
            throw HttpDataSourceException.createForIOException(
                    e, castNonNull(dataSpec), HttpDataSourceException.TYPE_READ);
        }
    }

    void cancelRequest() {
        Call call = activeCall;
        if (call != null) call.cancel();
    }

    @UnstableApi
    @Override
    public void close() {
        cancelRequest();
        activeCall = null;
        if (connectionEstablished) {
            connectionEstablished = false;
            transferEnded();
        }
        closeConnectionQuietly();
        response = null;
        dataSpec = null;
    }

    static boolean isWholeRange(String contentRange) {
        if (contentRange == null || !contentRange.startsWith("bytes 0-")) return false;
        String[] parts = contentRange.substring("bytes 0-".length()).trim().split("/");
        try {
            return parts.length == 2 && Long.parseLong(parts[0]) + 1 == Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * Ad filtering needs the whole playlist, and "bytes=0-" makes range-capable servers answer 206.
     * Every other request keeps the range: some CDNs refuse media requests that have none.
     */
    static boolean needsWholePlaylist(long position, long length, boolean removeAd, boolean allowGzip, String url) {
        if (!removeAd || position != 0 || length != C.LENGTH_UNSET) return false;
        return allowGzip || M3u8AdFilter.isLikelyM3u8("", url);
    }

    public static String buildRangeRequestHeader(long position, long length) {
        StringBuilder rangeValue = new StringBuilder();
        rangeValue.append("bytes=");
        rangeValue.append(position);
        rangeValue.append("-");
        if (length != C.LENGTH_UNSET) {
            rangeValue.append(position + length - 1);
        }
        return rangeValue.toString();
    }

    static void applyHeaders(Request.Builder builder, Map<String, String> defaults, Map<String, String> properties,
                             Map<String, String> request, @Nullable String userAgent, @Nullable String range, boolean allowGzip) {
        // Header names are case insensitive. Media3 owns byte offsets and a configured
        // User-Agent is a fallback for sources that did not supply their own.
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        mergeHeaders(headers, defaults);
        mergeHeaders(headers, properties);
        mergeHeaders(headers, request);
        // A source's probe range must not turn a full playlist request into a 206.
        headers.remove(HttpHeaders.RANGE);
        if (range != null) headers.put(HttpHeaders.RANGE, range);
        if (userAgent != null) headers.putIfAbsent(HttpHeaders.USER_AGENT, userAgent);
        // OkHttp only decompresses transparently when it supplies the gzip header.
        if (allowGzip && range == null) headers.remove(HttpHeaders.ACCEPT_ENCODING);
        else headers.put(HttpHeaders.ACCEPT_ENCODING, "identity");
        builder.headers(toHeaders(headers));
    }

    // Normalize before applying precedence and replacing transport headers.
    private static void mergeHeaders(Map<String, String> dest, Map<String, String> source) {
        source.forEach((name, value) -> {
            if (name != null && value != null) dest.put(name.trim(), value);
        });
    }

    /**
     * Source headers often carry Chinese referers or a trailing line break. The native engines send
     * them as they are, while OkHttp's checked setters throw and fail playback.
     */
    private static Headers toHeaders(Map<String, String> headers) {
        Headers.Builder result = new Headers.Builder();
        headers.forEach((name, value) -> {
            if (!name.matches("[!-~]+")) return;
            result.addUnsafeNonAscii(name, value.replaceAll("[\\x00-\\x08\\x0A-\\x1F\\x7F]", "").trim());
        });
        return result.build();
    }

    /** Establishes a connection. */
    private Request makeRequest(DataSpec dataSpec) throws HttpDataSourceException {
        long position = dataSpec.position;
        long length = dataSpec.length;

        @Nullable HttpUrl url = HttpUrl.parse(dataSpec.uri.toString());
        if (url == null) {
            throw new HttpDataSourceException(
                    "Malformed URL",
                    dataSpec,
                    PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
                    HttpDataSourceException.TYPE_OPEN);
        }

        Request.Builder builder = new Request.Builder().url(url);
        if (cacheControl != null) {
            builder.cacheControl(cacheControl);
        }

        boolean allowGzip = dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP);
        // The probe also opens plain media, so only its URL can say it needs the whole playlist.
        boolean playlistLoad = allowGzip && !(dataSpec.customData instanceof DetectingMediaSource.Probe);
        String range = needsWholePlaylist(position, length, Setting.isRemoveAd(), playlistLoad, url.toString())
                ? null : buildRangeRequestHeader(position, length);
        applyHeaders(builder, defaultRequestProperties == null ? Collections.emptyMap() : defaultRequestProperties.getSnapshot(),
                requestProperties.getSnapshot(), dataSpec.httpRequestHeaders, userAgent,
                range, allowGzip);

        @Nullable RequestBody requestBody = null;
        if (dataSpec.httpBody != null) {
            requestBody = RequestBody.create(dataSpec.httpBody);
        } else if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_POST) {
            // OkHttp requires a non-null body for POST requests.
            requestBody = RequestBody.create(Util.EMPTY_BYTE_ARRAY);
        }
        builder.method(dataSpec.getHttpMethodString(), requestBody);
        return builder.build();
    }

    /**
     * This method is an interrupt safe replacement of OkHttp Call.execute() which can get in bad
     * states if interrupted while writing to the shared connection socket.
     */
    private Response executeCall(Call call) throws IOException {
        SettableFuture<Response> future = SettableFuture.create();
        call.enqueue(
                new Callback() {
                    @Override
                    public void onFailure(Call call, IOException e) {
                        future.setException(e);
                    }

                    @Override
                    public void onResponse(Call call, Response response) {
                        if (!future.set(response)) response.close();
                    }
                });

        try {
            return future.get();
        } catch (InterruptedException e) {
            if (!future.cancel(true)) {
                try {
                    Response response = future.get();
                    response.close();
                } catch (ExecutionException | InterruptedException ignored) {
                    // The failed call has no response body to release.
                }
            }
            call.cancel();
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        } catch (ExecutionException ee) {
            if (ee.getCause() instanceof IOException) throw (IOException) ee.getCause();
            throw new IOException(ee);
        }
    }

    static long skipOffset(int responseCode, long position) {
        return responseCode == 200 ? position : 0;
    }

    static void discardPrefix(InputStream stream, long remaining, java.util.function.IntConsumer transferred)
            throws IOException {
        byte[] buffer = new byte[4096];
        while (remaining > 0) {
            int count = stream.read(buffer, 0, (int) min(remaining, buffer.length));
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            if (count < 0) throw new java.io.EOFException();
            if (count == 0) throw new IOException("No progress skipping media prefix");
            remaining -= count;
            transferred.accept(count);
        }
    }

    /**
     * Attempts to skip the specified number of bytes in full.
     *
     * @param bytesToSkip The number of bytes to skip.
     * @param dataSpec The {@link DataSpec}.
     * @throws HttpDataSourceException If the thread is interrupted during the operation, or an error
     *     occurs while reading from the source, or if the data ended before skipping the specified
     *     number of bytes.
     */
    private void skipFully(long bytesToSkip, DataSpec dataSpec) throws HttpDataSourceException {
        if (bytesToSkip == 0) {
            return;
        }
        try {
            discardPrefix(castNonNull(responseByteStream), bytesToSkip, this::bytesTransferred);
        } catch (java.io.EOFException end) {
            throw new HttpDataSourceException(dataSpec, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    HttpDataSourceException.TYPE_OPEN);
        } catch (HttpDataSourceException failure) {
            throw failure;
        } catch (IOException failure) {
            throw new HttpDataSourceException(failure, dataSpec, PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                    HttpDataSourceException.TYPE_OPEN);
        }
    }

    /**
     * Reads up to {@code length} bytes of data and stores them into {@code buffer}, starting at index
     * {@code offset}.
     *
     * <p>This method blocks until at least one byte of data can be read, the end of the opened range
     * is detected, or an exception is thrown.
     *
     * @param buffer The buffer into which the read data should be stored.
     * @param offset The start offset into {@code buffer} at which data should be written.
     * @param readLength The maximum number of bytes to read.
     * @return The number of bytes read, or {@link C#RESULT_END_OF_INPUT} if the end of the opened
     *     range is reached.
     * @throws IOException If an error occurs reading from the source.
     */
    private int readInternal(byte[] buffer, int offset, int readLength) throws IOException {
        if (readLength == 0) {
            return 0;
        }
        if (bytesToRead != C.LENGTH_UNSET) {
            long bytesRemaining = bytesToRead - bytesRead;
            if (bytesRemaining == 0) {
                return C.RESULT_END_OF_INPUT;
            }
            readLength = (int) min(readLength, bytesRemaining);
        }

        int read = castNonNull(responseByteStream).read(buffer, offset, readLength);
        if (read == -1) {
            return C.RESULT_END_OF_INPUT;
        }

        bytesRead += read;
        bytesTransferred(read);
        return read;
    }

    /** Closes the current connection quietly, if there is one. */
    private void closeConnectionQuietly() {
        if (response != null) {
            ResponseBody body = response.body();
            if (body != null) body.close();
        }
        responseByteStream = null;
    }
}
