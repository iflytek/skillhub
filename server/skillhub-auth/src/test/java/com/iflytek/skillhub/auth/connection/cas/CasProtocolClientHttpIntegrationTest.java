package com.iflytek.skillhub.auth.connection.cas;

import static com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration.Version.CAS_2_0;
import static com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration.Version.CAS_3_0;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_CONFIGURATION;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_RESPONSE;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_SERVICE;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_SUBJECT;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_TICKET;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.TIMEOUT;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.UNAVAILABLE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration.Version;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolClient.CasIdentity;
import com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.net.ssl.SSLSocketFactory;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class CasProtocolClientHttpIntegrationTest {
    private static final String HANDLE = "public_1234";
    private static final String TICKET = "ST-ticket+/?&pgtUrl=sentinel";
    private static final String SUCCESS_XML = xmlResponse("""
            <cas:authenticationSuccess><cas:user>Alice  王</cas:user></cas:authenticationSuccess>
            """);
    private static final String SUCCESS_JSON = """
            {"serviceResponse":{"authenticationSuccess":{"user":"Alice","proxyGrantingTicket":"PGTIOU-safe",
            "attributes":{"employeeId":["Case-Sensitive-17"],"isFromNewLogin":true,"memberOf":["Engineering"],
            "email":"alice@example.test"}}}}
            """;
    private static final String CASDOOR_XML = xmlResponse("""
            <cas:authenticationSuccess>
              <cas:user>Current Username</cas:user>
              <cas:proxyGrantingTicket>PGTIOU-ignore</cas:proxyGrantingTicket>
              <cas:attributes>
                <cas:email>alice@example.test</cas:email>
                <cas:userAttributes>
                  <cas:attribute name="id">employee&amp;17</cas:attribute>
                  <cas:attribute name="email">alice@example.test</cas:attribute>
                </cas:userAttributes>
              </cas:attributes>
            </cas:authenticationSuccess>
            """);

    private final List<Received> received = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private CasAccessProperties access;
    private CasProtocolClient client;
    private String endpoint;
    private String callback;
    private String service;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/cas/tenant";
        access = new CasAccessProperties();
        access.setEnabled(true);
        access.setAllowInsecureLoopback(true);
        access.setPublicBaseUrl("https://public.example.test/skills");
        access.setApprovedEndpoints(Map.of("employee", Set.of(endpoint)));
        client = new CasProtocolClient(access);
        callback = access.callbackUri(HANDLE).toASCIIString();
        service = callback + "?state=long_and_unpredictable-state_123456789";
    }

    @AfterEach
    void stop() {
        client.close();
        server.stop(0);
    }

    @Test
    void sendsIdenticalServiceAtLoginAndCas20Validation() {
        serve(exchange -> respond(exchange, 200, SUCCESS_XML));
        var connection = configuration(CAS_2_0, null);
        var login = client.loginUri(connection, service);

        assertThat(login.getPath()).isEqualTo("/cas/tenant/login");
        assertThat(queryParameters(login.getRawQuery())).containsExactlyEntriesOf(Map.of("service", service));
        assertThat(client.validate(connection, service, TICKET)).isEqualTo(new CasIdentity("Alice  王", "Alice  王", null));
        assertThat(received).containsExactly(new Received("/cas/tenant/serviceValidate", "application/xml",
                Map.of("service", service, "ticket", TICKET)));
    }

    @Test
    void requestsCas30JsonAndUsesVerifiedTextAttribute() {
        serve(exchange -> respond(exchange, 200, SUCCESS_JSON));

        assertThat(client.validate(configuration(CAS_3_0, "employeeId"), service, TICKET))
                .isEqualTo(new CasIdentity("Case-Sensitive-17", "Alice", "alice@example.test"));
        assertThat(received).containsExactly(new Received("/cas/tenant/p3/serviceValidate", "application/json, application/xml",
                Map.of("service", service, "ticket", TICKET, "format", "JSON")));
    }

    @Test
    void acceptsCasdoorXmlNamedAttributesAndIouInTheOriginalCas30Response() {
        serve(exchange -> respond(exchange, 200, CASDOOR_XML));

        assertThat(client.validate(configuration(CAS_3_0, "id"), service, TICKET))
                .isEqualTo(new CasIdentity("employee&17", "Current Username", "alice@example.test"));
        assertThat(received).containsExactly(new Received("/cas/tenant/p3/serviceValidate", "application/json, application/xml",
                Map.of("service", service, "ticket", TICKET, "format", "JSON")));
    }

    @Test
    void rejectsProxyTicketsUnapprovedEndpointsAndAlteredServiceBeforeNetworkIo() {
        serve(exchange -> respond(exchange, 200, SUCCESS_XML));
        var configuration = configuration(CAS_2_0, null);
        assertFailure(INVALID_TICKET, () -> client.validate(configuration, service, "PT-proxy-secret"));
        assertFailure(INVALID_TICKET, () -> client.validate(configuration, service, "ST-"));
        assertFailure(INVALID_TICKET, () -> client.validate(configuration, service, "ST-space space"));
        assertFailure(INVALID_SERVICE, () -> client.validate(configuration, service + "&state=changed", TICKET));
        assertFailure(INVALID_SERVICE, () -> client.validate(configuration, callback, TICKET));
        assertFailure(INVALID_SERVICE, () -> client.loginUri(configuration, service.replace("/skills/", "/other/")));
        assertFailure(INVALID_CONFIGURATION, () -> client.probe(
                new CasConnectionConfiguration("employee", endpoint + "/other", CAS_2_0, null), callback));
        assertThat(received).isEmpty();
    }

    @Test
    void refusesAnUnexpectedLoopbackAddressEvenWithAnApprovedBase() {
        String loopback = "https://127.0.0.2:9/cas";
        access.setApprovedEndpoints(Map.of("employee", Set.of(loopback)));

        assertFailure(INVALID_CONFIGURATION, () -> client.probe(
                new CasConnectionConfiguration("employee", loopback, CAS_2_0, null), callback));
    }

    @ParameterizedTest
    @ValueSource(strings = {"INVALID_TICKET", "INVALID_SERVICE"})
    void reportsTicketOrServiceRejectionWithoutUpstreamDetails(String code) {
        serve(exchange -> respond(exchange, 200, xmlResponse("""
                <cas:authenticationFailure code="%s">private upstream details</cas:authenticationFailure>
                """.formatted(code))));

        assertFailure(Reason.valueOf(code), () -> client.validate(configuration(CAS_2_0, null), service, TICKET));
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @MethodSource("probeRejections")
    void probesWithoutAnEmployeeTicket(Version version, int status, String body) {
        serve(exchange -> respond(exchange, status, body));

        client.probe(configuration(version, null), callback);

        var expected = version == CAS_3_0 ? Map.of("service", callback, "format", "JSON") : Map.of("service", callback);
        assertThat(received).singleElement().extracting(Received::query).isEqualTo(expected);
    }

    private static Stream<Arguments> probeRejections() {
        return Stream.of(
                Arguments.of(CAS_2_0, 200, xmlResponse("<cas:authenticationFailure code=\"INVALID_REQUEST\"/>")),
                Arguments.of(CAS_3_0, 403, """
                        {"serviceResponse":{"authenticationFailure":{"code":"INVALID_REQUEST","description":""}}}
                        """),
                Arguments.of(CAS_3_0, 200, """
                        {"serviceResponse":{"authenticationFailure":{"code":"INVALID_TICKET","description":"missing"}}}
                        """),
                Arguments.of(CAS_3_0, 200, xmlResponse("<cas:authenticationFailure code=\"INVALID_TICKET\"/>")));
    }

    @Test
    void refusesAnUnexpectedSuccessfulProbe() {
        serve(exchange -> respond(exchange, 200, SUCCESS_XML));

        assertFailure(INVALID_RESPONSE, () -> client.probe(configuration(CAS_2_0, null), callback));
        assertThat(received).hasSize(1);
    }

    @Test
    void refusesAClaimedSuccessOnAForbiddenHttpResponse() {
        serve(exchange -> respond(exchange, 403, SUCCESS_XML));

        assertFailure(INVALID_RESPONSE, () -> client.validate(configuration(CAS_2_0, null), service, TICKET));
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @MethodSource("invalidResponses")
    void rejectsMalformedOrProxiedResponses(Version version, String body) {
        serve(exchange -> respond(exchange, 200, body));

        assertFailure(INVALID_RESPONSE, () -> client.validate(configuration(version, null), service, TICKET));
        assertThat(received).hasSize(1);
    }

    private static Stream<Arguments> invalidResponses() {
        return Stream.of(
                Arguments.of(CAS_2_0, SUCCESS_JSON),
                Arguments.of(CAS_3_0, SUCCESS_JSON + "{}"),
                Arguments.of(CAS_3_0, SUCCESS_JSON.replace("\"user\":\"Alice\"", "\"user\":\"Alice\",\"user\":\"Other\"")),
                Arguments.of(CAS_3_0, SUCCESS_JSON.replace("\"attributes\"", "\"proxies\":[\"https://proxy.test\"],\"attributes\"")),
                Arguments.of(CAS_3_0, SUCCESS_JSON.replace("PGTIOU-safe", "PGT-not-an-iou")),
                Arguments.of(CAS_3_0, """
                        {"serviceResponse":{"authenticationSuccess":{"user":"Alice"},"proxySuccess":{"proxyTicket":"PT-test"}}}
                        """),
                Arguments.of(CAS_3_0, """
                        {"serviceResponse":{"authenticationSuccess":{"user":"Alice"},"authenticationFailure":{"code":"INVALID_TICKET"}}}
                        """),
                Arguments.of(CAS_3_0, xmlResponse("<cas:proxyFailure code=\"INVALID_TICKET\"/>")),
                Arguments.of(CAS_3_0, SUCCESS_XML.replace("</cas:authenticationSuccess>", """
                        <cas:proxies><cas:proxy>https://proxy.test</cas:proxy></cas:proxies></cas:authenticationSuccess>
                        """)),
                Arguments.of(CAS_2_0, xmlResponse("""
                        <cas:authenticationFailure code="INVALID_TICKET"/>
                        <cas:authenticationFailure code="INVALID_REQUEST"/>
                        """)),
                Arguments.of(CAS_2_0, SUCCESS_XML.replace("http://www.yale.edu/tp/cas", "urn:untrusted")),
                Arguments.of(CAS_2_0, "<!DOCTYPE cas:serviceResponse [<!ENTITY secret SYSTEM 'file:///nonexistent'>]>" + SUCCESS_XML),
                Arguments.of(CAS_2_0, SUCCESS_XML.replace("</cas:user>", "</cas:user><cas:attributes>"
                        + "<other:a xmlns:other=\"urn:extension\">" + "<other:b>".repeat(32) + "</other:b>".repeat(32)
                        + "</other:a></cas:attributes>")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"[]", "[\"first\",\"second\"]", "[\"same\",\"same\"]", "23", "\" alice\"", "\"\""})
    void refusesMissingAmbiguousOrNonTextSubject(String supplied) {
        serve(exchange -> respond(exchange, 200, SUCCESS_JSON.replace("[\"Case-Sensitive-17\"]", supplied)));

        assertFailure(INVALID_SUBJECT, () -> client.validate(configuration(CAS_3_0, "employeeId"), service, TICKET));
        assertThat(received).hasSize(1);
    }

    @Test
    void refusesAnXmlSubjectFromAnUntrustedNamespace() {
        String spoofed = CASDOOR_XML.replace("<cas:attribute name=\"id\">employee&amp;17</cas:attribute>",
                "<other:id xmlns:other=\"urn:untrusted\">spoofed</other:id>")
                .replace("<cas:userAttributes>", "").replace("</cas:userAttributes>", "");
        serve(exchange -> respond(exchange, 200, spoofed));

        assertFailure(INVALID_SUBJECT, () -> client.validate(configuration(CAS_3_0, "id"), service, TICKET));
    }

    @Test
    void doesNotFollowARedirect() {
        serve(exchange -> {
            exchange.getResponseHeaders().set("Location", endpoint + "/redirected");
            exchange.sendResponseHeaders(302, -1);
        });

        assertFailure(INVALID_RESPONSE, () -> client.validate(configuration(CAS_2_0, null), service, TICKET));
        assertThat(received).singleElement().extracting(Received::path).isEqualTo("/cas/tenant/serviceValidate");
    }

    @Test
    void doesNotResendAConsumedTicketWhenTheServerDropsTheConnection() {
        serve(HttpExchange::close);

        assertFailure(UNAVAILABLE, () -> client.validate(configuration(CAS_2_0, null), service, TICKET));
        assertThat(received).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 65537})
    void stopsReadingOversizedFixedAndChunkedBodies(long contentLength) {
        serve(exchange -> {
            exchange.sendResponseHeaders(200, contentLength);
            exchange.getResponseBody().write(new byte[65537]);
        });

        assertFailure(INVALID_RESPONSE, () -> client.validate(configuration(CAS_2_0, null), service, TICKET));
        assertThat(received).hasSize(1);
    }

    @Test
    void rejectsCompressedBodiesBeforeParsing() {
        serve(exchange -> {
            exchange.getResponseHeaders().set("Content-Encoding", "gzip");
            respond(exchange, 200, SUCCESS_XML);
        });

        assertFailure(INVALID_RESPONSE, () -> client.validate(configuration(CAS_2_0, null), service, TICKET));
        assertThat(received).hasSize(1);
    }

    @Test
    void deadlineIncludesSlowResponseBody() {
        var release = new CountDownLatch(1);
        serve(exchange -> {
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write('<');
            exchange.getResponseBody().flush();
            try {
                release.await(4, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        try (var fastClient = new CasProtocolClient(access,
                new CasValidationTransport(Duration.ofSeconds(1), (SSLSocketFactory) SSLSocketFactory.getDefault()))) {
            assertFailure(TIMEOUT, () -> fastClient.validate(configuration(CAS_2_0, null), service, TICKET));
            assertThat(received).hasSize(1);
        } finally {
            release.countDown();
        }
    }

    private CasConnectionConfiguration configuration(Version version, String subjectAttribute) {
        return new CasConnectionConfiguration("employee", endpoint, version, subjectAttribute);
    }

    private void serve(HttpHandler handler) {
        server.createContext("/", exchange -> {
            try (exchange) {
                received.add(new Received(exchange.getRequestURI().getPath(), exchange.getRequestHeaders().getFirst("Accept"),
                        queryParameters(exchange.getRequestURI().getRawQuery())));
                handler.handle(exchange);
            }
        });
    }

    private static void respond(HttpExchange exchange, int status, String response) throws IOException {
        byte[] body = response.getBytes(UTF_8);
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    private static String xmlResponse(String result) {
        return "<cas:serviceResponse xmlns:cas=\"http://www.yale.edu/tp/cas\">" + result + "</cas:serviceResponse>";
    }

    private static Map<String, String> queryParameters(String query) {
        Map<String, String> parameters = new HashMap<>();
        for (String parameter : query.split("&")) {
            String[] pair = parameter.split("=", 2);
            assertThat(parameters.put(pair[0], URLDecoder.decode(pair[1], UTF_8))).isNull();
        }
        return parameters;
    }

    static void assertFailure(Reason reason, ThrowingCallable operation) {
        assertThatExceptionOfType(CasProtocolException.class).isThrownBy(operation)
                .withMessage(reason.name()).withNoCause().extracting(CasProtocolException::reason).isEqualTo(reason);
    }

    private record Received(String path, String accept, Map<String, String> query) {
    }
}
