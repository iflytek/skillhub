package com.iflytek.skillhub.observability.tracing;

import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.otel.bridge.OtelTracer;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.micrometer.observation.autoconfigure.ObservationProperties;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class SkillHubTracingConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(TestApplication.class)
            .withPropertyValues(
                    "spring.flyway.enabled=false",
                    "spring.jpa.hibernate.ddl-auto=none"
            );

    @Test
    void httpTraceOmitsCasTicketQueriesAndConfirmationAttemptPaths() {
        var convention = new SkillHubTracingConfiguration().requestObservationConvention(new ObservationProperties());
        String callbackPath = "/portal/api/v1/auth/enterprise/cas/public-handle/callback";
        var callback = new MockHttpServletRequest("GET", callbackPath);
        callback.setContextPath("/portal");
        callback.setQueryString("ticket=ST-private&state=private-state");
        var confirmation = new MockHttpServletRequest("POST",
                "/portal/api/v1/auth/enterprise/confirmation/private-attempt/continue");
        confirmation.setContextPath("/portal");

        assertThat(convention.getHighCardinalityKeyValues(new ServerRequestObservationContext(
                callback, new MockHttpServletResponse())).toString())
                .contains(callbackPath).doesNotContain("ST-private", "private-state");
        assertThat(convention.getHighCardinalityKeyValues(new ServerRequestObservationContext(
                confirmation, new MockHttpServletResponse())).toString())
                .contains("/api/v1/auth/enterprise/confirmation/[redacted]").doesNotContain("private-attempt");
    }

    @Test
    void noneModeShouldUseNoopTracerAndNoOtelSdk() {
        contextRunner
                .withPropertyValues("skillhub.observability.tracing-mode=none")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(Tracer.class)).isSameAs(Tracer.NOOP);
                    assertThat(context).doesNotHaveBean(OpenTelemetry.class);
                    assertThat(context).doesNotHaveBean(OtlpHttpSpanExporter.class);
                });
    }

    @Test
    void externalAgentModeShouldUseNoopTracerAndNoOtelSdk() {
        contextRunner
                .withPropertyValues("skillhub.observability.tracing-mode=external-agent")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(Tracer.class)).isSameAs(Tracer.NOOP);
                    assertThat(context).doesNotHaveBean(OpenTelemetry.class);
                    assertThat(context).doesNotHaveBean(OtlpHttpSpanExporter.class);
                });
    }

    @Test
    void otelSdkModeWithoutEndpointShouldCreateInProcessTracerOnly() {
        contextRunner
                .withPropertyValues(
                        "skillhub.observability.tracing-mode=otel-sdk",
                        "management.tracing.sampling.probability=1.0",
                        "management.tracing.baggage.enabled=false",
                        "management.tracing.propagation.type=W3C"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(Tracer.class)).isInstanceOf(OtelTracer.class);
                    assertThat(context).hasSingleBean(OpenTelemetry.class);
                    assertThat(context).doesNotHaveBean(OtlpHttpSpanExporter.class);
                });
    }

    @Test
    void otelSdkModeWithEmptyEndpointShouldCreateInProcessTracerOnly() {
        contextRunner
                .withPropertyValues(
                        "skillhub.observability.tracing-mode=otel-sdk",
                        "management.opentelemetry.tracing.export.otlp.endpoint=",
                        "management.tracing.sampling.probability=1.0",
                        "management.tracing.baggage.enabled=false",
                        "management.tracing.propagation.type=W3C"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(Tracer.class)).isInstanceOf(OtelTracer.class);
                    assertThat(context).hasSingleBean(OpenTelemetry.class);
                    assertThat(context).doesNotHaveBean(OtlpHttpSpanExporter.class);
                });
    }

    @Test
    void otelSdkModeShouldCreateExporterOnlyWhenEndpointIsConfigured() {
        contextRunner
                .withPropertyValues(
                        "skillhub.observability.tracing-mode=otel-sdk",
                        "management.opentelemetry.tracing.export.otlp.endpoint=http://127.0.0.1:4318/v1/traces"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(OtlpHttpSpanExporter.class);
                });
    }

    @Test
    void nonOtelModeShouldRejectConfiguredOtlpEndpoint() {
        contextRunner
                .withPropertyValues(
                        "skillhub.observability.tracing-mode=none",
                        "management.opentelemetry.tracing.export.otlp.endpoint=http://127.0.0.1:4318/v1/traces"
                )
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void otelSdkModeShouldRejectDisabledTracing() {
        contextRunner
                .withPropertyValues(
                        "skillhub.observability.tracing-mode=otel-sdk",
                        "management.tracing.enabled=false"
                )
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @Tag("process-global-otel-context")
    void otelSdkScopeShouldPublishTraceCorrelationToMdc() {
        // Boot installs its process-wide OTel event publisher during SpringApplication startup.
        try (var context = new SpringApplicationBuilder(TestApplication.class).web(WebApplicationType.NONE)
                .run("--spring.config.name=tracing-mdc-test", "--spring.flyway.enabled=false",
                        "--spring.jpa.hibernate.ddl-auto=none", "--skillhub.observability.tracing-mode=otel-sdk",
                        "--management.tracing.sampling.probability=1.0")) {
            Tracer tracer = context.getBean(Tracer.class);
            var span = tracer.nextSpan().name("test-span").start();
            try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
                assertThat(MDC.get("traceId")).hasSize(32).isEqualTo(span.context().traceId());
                assertThat(MDC.get("spanId")).hasSize(16).isEqualTo(span.context().spanId());
            } finally {
                span.end();
                MDC.clear();
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(SkillHubTracingConfiguration.class)
    static class TestApplication {
    }
}
