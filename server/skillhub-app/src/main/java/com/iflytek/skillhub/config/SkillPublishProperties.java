package com.iflytek.skillhub.config;

import com.iflytek.skillhub.domain.skill.validation.SkillPackagePolicy;
import com.iflytek.skillhub.domain.skill.metadata.SkillMetadataParser;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.Set;

@Component
@ConfigurationProperties(prefix = "skillhub.publish")
public class SkillPublishProperties {

    /** Finite upper bound for the configurable overview limit (self-hosted opt-in). */
    public static final int MAX_OVERVIEW_LENGTH_CEILING = SkillMetadataParser.MAX_OVERVIEW_LENGTH_CEILING;

    private int maxFileCount = 100;
    private long maxSingleFileSize = 10 * 1024 * 1024;  // 10MB
    private long maxPackageSize = 100 * 1024 * 1024;
    private int overviewMaxLength = 20_000;
    private Set<String> allowedFileExtensions = new LinkedHashSet<>(SkillPackagePolicy.ALLOWED_EXTENSIONS);

    public int getMaxFileCount() {
        return maxFileCount;
    }

    public void setMaxFileCount(int maxFileCount) {
        this.maxFileCount = maxFileCount;
    }

    public long getMaxSingleFileSize() {
        return maxSingleFileSize;
    }

    public void setMaxSingleFileSize(long maxSingleFileSize) {
        this.maxSingleFileSize = maxSingleFileSize;
    }

    public long getMaxPackageSize() {
        return maxPackageSize;
    }

    public void setMaxPackageSize(long maxPackageSize) {
        this.maxPackageSize = maxPackageSize;
    }

    public int getOverviewMaxLength() {
        return overviewMaxLength;
    }

    public void setOverviewMaxLength(int overviewMaxLength) {
        if (overviewMaxLength < 1 || overviewMaxLength > MAX_OVERVIEW_LENGTH_CEILING) {
            throw new IllegalArgumentException(
                    "skillhub.publish.overview-max-length must be between 1 and "
                            + MAX_OVERVIEW_LENGTH_CEILING + ", got " + overviewMaxLength);
        }
        this.overviewMaxLength = overviewMaxLength;
    }

    public Set<String> getAllowedFileExtensions() {
        return allowedFileExtensions;
    }

    public void setAllowedFileExtensions(Set<String> allowedFileExtensions) {
        this.allowedFileExtensions = new LinkedHashSet<>(allowedFileExtensions);
    }
}
