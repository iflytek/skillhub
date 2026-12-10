package com.iflytek.skillhub.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

public final class SamlLoginConnection {
    private SamlLoginConnection() { }

    private interface Input {
        @JsonAnySetter
        default void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unsupported SAML connection field");
        }
    }

    @Schema(name = "SamlLoginConnectionCreate")
    public record Create(@NotBlank @Size(max = 128) String displayName) implements Input { }

    @Schema(name = "SamlMetadataImport")
    public record Metadata(@NotBlank @Size(max = 262144) String metadataXml) implements Input { }

    @Schema(name = "SamlLoginConnectionRevision")
    public record Revision(@NotBlank @Size(max = 64) String expectedRevisionId,
            @NotBlank @Size(max = 262144) String metadataXml, @Size(max = 256) String subjectAttribute,
            @NotEmpty @Size(max = 2) List<@Pattern(regexp = "[0-9A-F]{64}") String> approvedFingerprints,
            @AssertTrue boolean stableSubjectConfirmed) implements Input { }

    @Schema(name = "SamlLoginConnectionRotate")
    public record Rotate(@NotBlank @Size(max = 64) String expectedRevisionId) implements Input { }

    @Schema(name = "SamlLoginConnectionRollback")
    public record Rollback(@NotBlank @Size(max = 64) String expectedRevisionId,
                           @NotBlank @Size(max = 64) String sourceRevisionId) implements Input { }

    @Schema(name = "SamlCertificateRevoke")
    public record Revoke(@NotBlank @Pattern(regexp = "[0-9A-F]{64}") String fingerprint, @AssertTrue boolean confirmed) implements Input { }

    @Schema(name = "SamlCertificateSummary")
    public record Certificate(String fingerprint, Instant notBefore, Instant notAfter, boolean revoked) { }

    @Schema(name = "SamlMetadataPreview")
    public record Preview(String issuer, String ssoUrl, List<Certificate> idpCertificates) { }

    @Schema(name = "SamlLoginConnectionSettings")
    public record Settings(String issuer, String ssoUrl, String subjectAttribute,
                           List<Certificate> idpCertificates, Certificate spCertificate) { }
}
