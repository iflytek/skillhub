package com.iflytek.skillhub.search.postgres;

import com.openai.core.RequestOptions;
import com.openai.core.http.Headers;
import com.openai.core.http.HttpMethod;
import com.openai.core.http.HttpResponse;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * OpenAI transport for the discovery providers: no redirects, bounded response bodies and explicit
 * timeouts. Connection reuse and pooling stay in the JDK client.
 */
final class DiscoveryHttpClient implements com.openai.core.http.HttpClient {
    private final HttpClient http;
    private final Duration requestTimeout;
    private final long maxResponseBytes;

    DiscoveryHttpClient(Duration connectTimeout, Duration requestTimeout, long maxResponseBytes) {
        this.http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.requestTimeout = requestTimeout;
        this.maxResponseBytes = maxResponseBytes;
    }

    @Override
    public HttpResponse execute(com.openai.core.http.HttpRequest request, RequestOptions options) {
        try {
            var builder = HttpRequest.newBuilder(uri(request)).timeout(requestTimeout);
            for (String name : request.headers().names()) {
                for (String value : request.headers().values(name)) {
                    builder.header(name, value);
                }
            }
            byte[] body = body(request.body());
            builder.method(method(request.method()),
                    body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body));
            var response = http.send(builder.build(), BodyHandlers.ofInputStream());
            return new Response(response.statusCode(), headers(response), bounded(response.body()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while calling the discovery provider", e);
        }
    }

    @Override
    public CompletableFuture<HttpResponse> executeAsync(com.openai.core.http.HttpRequest request, RequestOptions options) {
        return CompletableFuture.supplyAsync(() -> execute(request, options));
    }

    @Override
    public void close() {
        // The JDK client is shared for the lifetime of the application bean.
    }

    private static URI uri(com.openai.core.http.HttpRequest request) {
        String baseUrl = request.baseUrl();
        StringBuilder url = new StringBuilder(baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl);
        for (String segment : request.pathSegments()) {
            url.append('/').append(encode(segment));
        }
        var params = request.queryParams();
        if (!params.isEmpty()) {
            char separator = '?';
            for (String key : params.keys()) {
                for (String value : params.values(key)) {
                    url.append(separator).append(encode(key)).append('=').append(encode(value));
                    separator = '&';
                }
            }
        }
        return URI.create(url.toString());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String method(HttpMethod method) {
        return method.name();
    }

    private static byte[] body(com.openai.core.http.HttpRequestBody body) throws IOException {
        if (body == null) {
            return null;
        }
        try (body; var out = new ByteArrayOutputStream()) {
            body.writeTo(out);
            return out.toByteArray();
        }
    }

    private static Headers headers(java.net.http.HttpResponse<?> response) {
        var builder = Headers.builder();
        response.headers().map().forEach((name, values) -> builder.put(name, values));
        return builder.build();
    }

    private InputStream bounded(InputStream stream) {
        return new FilterInputStream(stream) {
            private long read;

            @Override
            public int read() throws IOException {
                int value = super.read();
                if (value >= 0) {
                    count(1);
                }
                return value;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = super.read(buffer, offset, length);
                count(read);
                return read;
            }

            @Override
            public long skip(long count) throws IOException {
                long skipped = super.skip(count);
                count(skipped);
                return skipped;
            }

            private void count(long bytes) throws IOException {
                if (bytes <= 0) {
                    return;
                }
                read += bytes;
                if (read > maxResponseBytes) {
                    throw new IOException("Discovery provider response exceeded the size limit");
                }
            }
        };
    }

    private record Response(int statusCode, Headers headers, InputStream body) implements HttpResponse {
        @Override
        public void close() {
            try {
                body.close();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }
}
