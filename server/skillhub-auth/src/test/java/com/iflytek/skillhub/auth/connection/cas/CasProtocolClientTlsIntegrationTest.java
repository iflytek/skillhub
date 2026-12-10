package com.iflytek.skillhub.auth.connection.cas;

import static com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration.Version.CAS_2_0;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolClientHttpIntegrationTest.assertFailure;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.TLS_VALIDATION_FAILED;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.ByteArrayInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Test;

class CasProtocolClientTlsIntegrationTest {
    // Test-only self-signed leaf and private key for an isolated loopback HTTPS server.
    private static final String SERVER_KEY = """
            MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgkN7gQyGbnSs4cyQPXGVNMSxuLG0hf3kx8R2A5Pj4Q/6hRANCAARN
            hsbdq7ZE+g6hXEcAamgTvA1GWThd4BgH5HQPzz6PM0oZ0i/kGQFwnCVm/2u2yP2meoLEI3XPhEAIJ8CQhfnb
            """;
    private static final String SERVER_CERT = """
            MIIBYTCCAQigAwIBAgIURFEE/JvtCilIkjPQXE9Zw2S5QsIwCgYIKoZIzj0EAwIwGzEZMBcGA1UEAwwQY2FzLXRlc3QuaW52YWxp
            ZDAgFw0yMDAxMDEwMDAwMDBaGA8yMTIwMDEwMTAwMDAwMFowGzEZMBcGA1UEAwwQY2FzLXRlc3QuaW52YWxpZDBZMBMGByqG
            SM49AgEGCCqGSM49AwEHA0IABE2Gxt2rtkT6DqFcRwBqaBO8DUZZOF3gGAfkdA/PPo8zShnSL+QZAXCcJWb/a7bI/aZ6gsQj
            dc+EQAgnwJCF+dujKDAmMA8GA1UdEQQIMAaHBH8AAAEwEwYDVR0lBAwwCgYIKwYBBQUHAwEwCgYIKoZIzj0EAwIDRwAwRAIg
            NzyOpVLrFeAS9ko68syV2DUuq6OuLqpAhccwufRmkPQCIHqX07j2Sqfy74b/bF3DlmxXgG+gcF1bcO8AHd2xFCzy
            """;

    @Test
    void sendsTicketsOnlyAfterSuccessfulCertificateValidation() throws Exception {
        var fixture = tlsFixture();
        var calls = new AtomicInteger();
        var server = serve("127.0.0.1", fixture.serverContext(), calls);
        try {
            var configuration = configuration("127.0.0.1", server);
            var access = access(configuration);
            String service = access.callbackUri("public_handle_123") + "?state=test_state";
            try (var untrustedClient = new CasProtocolClient(access)) {
                assertFailure(TLS_VALIDATION_FAILED, () -> untrustedClient.validate(configuration, service, "ST-example"));
                assertThat(calls).hasValue(0);
            }
            try (var trustedClient = new CasProtocolClient(access,
                    new CasValidationTransport(Duration.ofSeconds(5), fixture.clientContext().getSocketFactory()))) {
                assertThat(trustedClient.validate(configuration, service, "ST-example").subject()).isEqualTo("verified");
                assertThat(calls).hasValue(1);
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void checksTheEndpointHostnameEvenWithATrustedCertificate() throws Exception {
        var fixture = tlsFixture();
        var calls = new AtomicInteger();
        var server = serve("localhost", fixture.serverContext(), calls);
        try {
            var configuration = configuration("localhost", server);
            var access = access(configuration);
            String service = access.callbackUri("public_handle_123") + "?state=test_state";
            try (var client = new CasProtocolClient(access,
                    new CasValidationTransport(Duration.ofSeconds(5), fixture.clientContext().getSocketFactory()))) {
                assertFailure(TLS_VALIDATION_FAILED, () -> client.validate(configuration, service, "ST-example"));
                assertThat(calls).hasValue(0);
            }
        } finally {
            server.stop(0);
        }
    }

    private static HttpsServer serve(String host, SSLContext tls, AtomicInteger calls) throws Exception {
        var address = InetAddress.getAllByName(host)[0];
        var server = HttpsServer.create(new InetSocketAddress(address, 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/cas/serviceValidate", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                byte[] body = """
                        <cas:serviceResponse xmlns:cas="http://www.yale.edu/tp/cas">
                          <cas:authenticationSuccess><cas:user>verified</cas:user></cas:authenticationSuccess>
                        </cas:serviceResponse>
                        """.getBytes(UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        return server;
    }

    private static CasConnectionConfiguration configuration(String host, HttpsServer server) {
        String base = "https://" + host + ":" + server.getAddress().getPort() + "/cas";
        return new CasConnectionConfiguration("employee", base, CAS_2_0, null);
    }

    private static CasAccessProperties access(CasConnectionConfiguration configuration) {
        var props = new CasAccessProperties();
        props.setEnabled(true);
        props.setApprovedEndpoints(Map.of("employee", Set.of(configuration.serverUrl())));
        props.setPublicBaseUrl("https://app.example.test");
        return props;
    }

    private static TlsFixture tlsFixture() throws Exception {
        var decoder = Base64.getMimeDecoder();
        var privateKey = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(decoder.decode(SERVER_KEY)));
        Certificate certificate = CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(decoder.decode(SERVER_CERT)));
        var serverStore = KeyStore.getInstance("PKCS12");
        serverStore.load(null, null);
        char[] fixturePassword = {};
        serverStore.setKeyEntry("test", privateKey, fixturePassword, new Certificate[] {certificate});
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(serverStore, fixturePassword);
        var serverContext = SSLContext.getInstance("TLS");
        serverContext.init(keyManagers.getKeyManagers(), null, null);

        var trustStore = KeyStore.getInstance("PKCS12");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("test", certificate);
        var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trustStore);
        var clientContext = SSLContext.getInstance("TLS");
        clientContext.init(null, trustManagers.getTrustManagers(), null);
        return new TlsFixture(serverContext, clientContext);
    }

    private record TlsFixture(SSLContext serverContext, SSLContext clientContext) {
    }
}
