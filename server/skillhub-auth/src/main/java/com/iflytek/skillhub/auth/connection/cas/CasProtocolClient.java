package com.iflytek.skillhub.auth.connection.cas;

import static com.iflytek.skillhub.auth.connection.cas.CasConnectionConfiguration.Version.CAS_3_0;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_RESPONSE;
import static com.iflytek.skillhub.auth.connection.cas.CasProtocolException.Reason.INVALID_TICKET;
import static java.nio.charset.StandardCharsets.UTF_8;

import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.time.Duration;
import javax.net.ssl.SSLSocketFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

/** Builds the CAS login redirect and verifies a direct Service Ticket against the approved server. */
@Component
public class CasProtocolClient implements AutoCloseable {
    private final CasAccessProperties access;
    private final CasValidationTransport transport;

    @Autowired
    public CasProtocolClient(CasAccessProperties access) {
        this(access, new CasValidationTransport(Duration.ofSeconds(5), (SSLSocketFactory) SSLSocketFactory.getDefault()));
    }

    CasProtocolClient(CasAccessProperties access, CasValidationTransport transport) {
        this.access = access;
        this.transport = transport;
    }

    public URI loginUri(CasConnectionConfiguration configuration, String service) {
        access.validateApproval(configuration);
        access.validateService(service, true);
        return URI.create(configuration.serverUrl() + "/login?service=" + UriUtils.encode(service, UTF_8));
    }

    public void probe(CasConnectionConfiguration configuration, String service) {
        switch (exchange(configuration, service, null)) {
            case CasResponseParser.Rejection.INVALID_REQUEST, CasResponseParser.Rejection.INVALID_TICKET -> { }
            case CasResponseParser.Rejection rejection -> throw new CasProtocolException(rejection.reason());
            case CasResponseParser.Success success -> throw new CasProtocolException(INVALID_RESPONSE);
        }
    }

    public CasIdentity validate(CasConnectionConfiguration configuration, String service, String ticket) {
        if (!isServiceTicket(ticket)) {
            throw new CasProtocolException(INVALID_TICKET);
        }
        return switch (exchange(configuration, service, ticket)) {
            case CasResponseParser.Success success -> success.identity();
            case CasResponseParser.Rejection rejection -> throw new CasProtocolException(rejection.reason());
        };
    }

    public static boolean isServiceTicket(String ticket) {
        return hasOpaqueTokenPrefix(ticket, "ST-");
    }

    static boolean hasOpaqueTokenPrefix(String token, String prefix) {
        return token != null && token.startsWith(prefix) && token.length() > prefix.length() && token.length() <= 2048
                && token.chars().allMatch(character -> character >= 0x21 && character <= 0x7e);
    }

    private CasResponseParser.Result exchange(CasConnectionConfiguration configuration, String service, String ticket) {
        access.validateApproval(configuration);
        access.validateService(service, ticket != null);
        boolean jsonPreferred = configuration.version() == CAS_3_0;
        String query = (jsonPreferred ? "/p3/serviceValidate" : "/serviceValidate")
                + "?service=" + UriUtils.encode(service, UTF_8)
                + (jsonPreferred ? "&format=JSON" : "")
                + (ticket == null ? "" : "&ticket=" + UriUtils.encode(ticket, UTF_8));
        var response = transport.exchange(URI.create(configuration.serverUrl() + query), jsonPreferred);
        var parsed = CasResponseParser.parse(configuration, response.bytes());
        if (response.status() >= 400 && parsed instanceof CasResponseParser.Success) {
            throw new CasProtocolException(INVALID_RESPONSE);
        }
        return parsed;
    }

    @PreDestroy
    @Override
    public void close() {
        transport.close();
    }

    public record CasIdentity(String subject, String principal, String email) {
        @Override
        public String toString() {
            return "CasIdentity[redacted]";
        }
    }
}
