package com.iflytek.skillhub.observability.business;

import com.iflytek.skillhub.observability.tracing.SkillHubTracingConfiguration;
import io.micrometer.tracing.Tracer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

/** Production configurations must coexist in the same startup, before any raw test context. */
@Tag("process-global-otel-context")
class BusinessLogsTracingCoexistenceTest {
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({SkillHubTracingConfiguration.class, BusinessLogsConfiguration.class})
    static class Application {}

    @Test
    void enablingBusinessLogsPreservesTraceAndSpanCorrelation() {
        try (var context = new SpringApplicationBuilder(Application.class).web(WebApplicationType.NONE)
                .run("--spring.config.name=tracing-mdc-test", "--spring.flyway.enabled=false",
                        "--spring.jpa.hibernate.ddl-auto=none", "--skillhub.observability.tracing-mode=otel-sdk",
                        "--management.tracing.sampling.probability=1",
                        "--skillhub.observability.business-logs.enabled=true",
                        "--skillhub.observability.business-logs.endpoint=http://127.0.0.1:4318/v1/logs")) {
            assertThat(context.getBeansOfType(BusinessLogsPipeline.class)).hasSize(1);
            Tracer tracer = context.getBean(Tracer.class);
            var span = tracer.nextSpan().name("business-logs-coexistence").start();
            try (var ignored = tracer.withSpan(span)) {
                assertThat(MDC.get("traceId")).isEqualTo(span.context().traceId()).hasSize(32);
                assertThat(MDC.get("spanId")).isEqualTo(span.context().spanId()).hasSize(16);
            } finally {
                span.end();
                MDC.clear();
            }
        }
    }
}
