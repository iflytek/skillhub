package com.iflytek.skillhub.auth.connection.cas;

import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_CONFIGURATION;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_RESPONSE;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.TLS_VALIDATION_FAILED;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.TIMEOUT;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.UNAVAILABLE;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.Method;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.http.impl.io.DefaultBHttpClientConnectionFactory;
import org.apache.hc.core5.http.message.BasicClassicHttpRequest;
import org.apache.hc.core5.io.CloseMode;

/** Direct HTTP framing on one socket. No client retry, redirect, proxy, or credential logging. */
final class CasValidationTransport implements AutoCloseable {
    private static final int MAX_RESPONSE_BYTES = 64 * 1024;
    private static final int MAX_PARALLEL_REQUESTS = 16;
    private static final byte[] CLOUD_METADATA_IPV6 = {
        (byte) 0xfd, 0, 0x0e, (byte) 0xc2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x02, 0x54
    };
    private static final DefaultBHttpClientConnectionFactory CONNECTIONS = DefaultBHttpClientConnectionFactory.builder()
            .http1Config(Http1Config.custom().setMaxHeaderCount(64).setMaxLineLength(8192).build())
            .build();

    private final int timeoutMillis;
    private final SSLSocketFactory tlsFactory;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(
            0, MAX_PARALLEL_REQUESTS, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
            Thread.ofPlatform().daemon().name("cas-validation-", 1).factory());

    CasValidationTransport(Duration timeout, SSLSocketFactory tlsFactory) {
        this.timeoutMillis = Math.toIntExact(timeout.toMillis());
        this.tlsFactory = tlsFactory;
    }

    Response exchange(URI endpoint, boolean jsonPreferred) {
        try (Socket socket = new Socket(Proxy.NO_PROXY)) {
            Future<Response> response = workers.submit(() -> read(socket, endpoint, jsonPreferred));
            try {
                return response.get(timeoutMillis, TimeUnit.MILLISECONDS);
            } catch (TimeoutException exception) {
                response.cancel(true);
                throw new CasProtocolException(TIMEOUT);
            } catch (InterruptedException exception) {
                response.cancel(true);
                Thread.currentThread().interrupt();
                throw new CasProtocolException(UNAVAILABLE);
            } catch (ExecutionException exception) {
                if (exception.getCause() instanceof CasProtocolException failure) {
                    throw failure;
                }
                throw new CasProtocolException(UNAVAILABLE);
            }
        } catch (IOException | RejectedExecutionException exception) {
            throw new CasProtocolException(UNAVAILABLE);
        }
    }

    private Response read(Socket socket, URI endpoint, boolean jsonPreferred) {
        try {
            boolean tls = "https".equals(endpoint.getScheme());
            String host = endpoint.getHost();
            int port = endpoint.getPort() == -1 ? (tls ? 443 : 80) : endpoint.getPort();
            InetAddress address = resolve(host);
            socket.connect(new InetSocketAddress(address, port), Math.min(3000, timeoutMillis));
            socket.setSoTimeout(timeoutMillis);
            var connection = CONNECTIONS.createConnection(tls ? secureSocket(socket, host, port) : socket);
            try {
                var request = new BasicClassicHttpRequest(Method.GET, endpoint.getRawPath() + "?" + endpoint.getRawQuery());
                request.setHeader(HttpHeaders.HOST, endpoint.getRawAuthority());
                request.setHeader(HttpHeaders.CONNECTION, "close");
                request.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
                request.setHeader(HttpHeaders.ACCEPT_ENCODING, "identity");
                request.setHeader(HttpHeaders.ACCEPT, jsonPreferred ? "application/json, application/xml" : "application/xml");
                connection.sendRequestHeader(request);
                connection.flush();
                var response = connection.receiveResponseHeader();
                int status = response.getCode();
                if ((status < 200 || status >= 300) && status != 400 && status != 403) {
                    throw new CasProtocolException(status >= 500 ? UNAVAILABLE : INVALID_RESPONSE);
                }
                Header[] encodings = response.getHeaders(HttpHeaders.CONTENT_ENCODING);
                if (encodings.length > 1 || encodings.length == 1 && !"identity".equalsIgnoreCase(encodings[0].getValue())) {
                    throw new CasProtocolException(INVALID_RESPONSE);
                }
                connection.receiveResponseEntity(response);
                HttpEntity entity = response.getEntity();
                if (entity == null || entity.getContentLength() > MAX_RESPONSE_BYTES) {
                    throw new CasProtocolException(INVALID_RESPONSE);
                }
                byte[] bytes = entity.getContent().readNBytes(MAX_RESPONSE_BYTES + 1);
                if (bytes.length > MAX_RESPONSE_BYTES) {
                    throw new CasProtocolException(INVALID_RESPONSE);
                }
                return new Response(status, bytes);
            } finally {
                // Closing an unread entity stream can drain it. Close the socket directly instead.
                connection.close(CloseMode.IMMEDIATE);
            }
        } catch (SSLException exception) {
            throw new CasProtocolException(TLS_VALIDATION_FAILED);
        } catch (SocketTimeoutException exception) {
            throw new CasProtocolException(TIMEOUT);
        } catch (HttpException exception) {
            throw new CasProtocolException(INVALID_RESPONSE);
        } catch (IOException exception) {
            throw new CasProtocolException(UNAVAILABLE);
        }
    }

    private SSLSocket secureSocket(Socket socket, String host, int port) throws IOException {
        SSLSocket secured = (SSLSocket) tlsFactory.createSocket(socket, host, port, true);
        var parameters = secured.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        secured.setSSLParameters(parameters);
        secured.startHandshake();
        return secured;
    }

    private static InetAddress resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = InetAddress.getAllByName(host);
        boolean loopback = CasConnectionConfiguration.isLoopbackHost(host);
        if (addresses.length == 0 || addresses.length > 16
                || Arrays.stream(addresses).anyMatch(address -> address.isLoopbackAddress() != loopback
                        || address.isAnyLocalAddress() || address.isLinkLocalAddress() || address.isMulticastAddress()
                        || Arrays.equals(address.getAddress(), CLOUD_METADATA_IPV6))) {
            throw new CasProtocolException(INVALID_CONFIGURATION);
        }
        // Connect to the checked address. The original hostname is used for TLS and Host.
        return addresses[0];
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }

    record Response(int status, byte[] bytes) {}
}
