package com.iflytek.skillhub.service;

import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The persisted enable interval is shared by every instance in a deployment. */
@Component
public class NamespaceEnrollmentGate {
    private final JdbcTemplate jdbc;
    private final boolean configuredEnabled;
    private final boolean supportedDatabase;

    public NamespaceEnrollmentGate(JdbcTemplate jdbc, EntityManagerFactory entities,
                                   @Value("${skillhub.namespace.enrollment.enabled:false}") boolean configuredEnabled) {
        this.jdbc = jdbc;
        this.configuredEnabled = configuredEnabled;
        this.supportedDatabase = entities.unwrap(SessionFactoryImplementor.class).getJdbcServices().getDialect()
                instanceof PostgreSQLDialect;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void synchronizeConfiguration() {
        if (!supportedDatabase) {
            return;
        }
        jdbc.update("""
                UPDATE namespace_enrollment_gate
                SET enabled = ?, changed_at = clock_timestamp()
                WHERE id = 1 AND enabled <> ?
                """, configuredEnabled, configuredEnabled);
    }

    public Optional<Instant> enabledSince() {
        return enabledSince("");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Instant> lockEnabledSince() {
        return enabledSince(" FOR SHARE");
    }

    boolean capturesFacts() {
        return supportedDatabase;
    }

    private Optional<Instant> enabledSince(String lock) {
        if (!supportedDatabase || !configuredEnabled) {
            return Optional.empty();
        }
        return jdbc.query("SELECT changed_at FROM namespace_enrollment_gate WHERE id = 1 AND enabled" + lock,
                (rs, row) -> rs.getObject(1, OffsetDateTime.class).toInstant()).stream().findFirst();
    }
}
