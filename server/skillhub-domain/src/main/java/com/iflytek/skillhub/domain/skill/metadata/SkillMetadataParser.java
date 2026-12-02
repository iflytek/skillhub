package com.iflytek.skillhub.domain.skill.metadata;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parses `SKILL.md` frontmatter and body content into the normalized metadata model used by the
 * publish pipeline.
 */
public class SkillMetadataParser {

    private static final String FRONTMATTER_DELIMITER = "---";
    private static final int MAX_YAML_ALIASES = 20;
    private static final int MAX_YAML_NESTING_DEPTH = 20;
    private static final int MAX_YAML_CODE_POINTS = 200_000;
    /** Finite upper bound for the configurable overview limit. */
    public static final int MAX_OVERVIEW_LENGTH_CEILING = 200_000;
    /**
     * Allowed skill version charset, mirroring {@code docs/07-skill-protocol.md}
     * and the suite bundle {@code PORTABLE_VERSION_PATTERN}. Intentionally not
     * strict semver: {@code v19.1}, {@code 2.0} and generated {@code yyyyMMdd.HHmmss}
     * versions are all valid.
     */
    static final java.util.regex.Pattern VERSION_PATTERN =
            java.util.regex.Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}");
    private final int maxOverviewLength;

    public SkillMetadataParser() {
        this(20_000);
    }

    public SkillMetadataParser(int maxOverviewLength) {
        if (maxOverviewLength < 1 || maxOverviewLength > MAX_OVERVIEW_LENGTH_CEILING) {
            throw new IllegalArgumentException(
                    "maxOverviewLength must be between 1 and " + MAX_OVERVIEW_LENGTH_CEILING
                            + ", got " + maxOverviewLength);
        }
        this.maxOverviewLength = maxOverviewLength;
    }

    public int getMaxOverviewLength() {
        return maxOverviewLength;
    }

    public SkillMetadata parse(String content) {
        if (content == null || content.isBlank()) {
            throw new DomainBadRequestException("error.skill.metadata.content.empty");
        }

        String trimmedContent = content.trim();

        if (!trimmedContent.startsWith(FRONTMATTER_DELIMITER)) {
            throw new DomainBadRequestException("error.skill.metadata.frontmatter.missingStart");
        }

        int firstDelimiterEnd = trimmedContent.indexOf('\n', FRONTMATTER_DELIMITER.length());
        if (firstDelimiterEnd == -1) {
            throw new DomainBadRequestException("error.skill.metadata.frontmatter.missingContent");
        }

        int secondDelimiterStart = trimmedContent.indexOf(FRONTMATTER_DELIMITER, firstDelimiterEnd + 1);
        if (secondDelimiterStart == -1) {
            throw new DomainBadRequestException("error.skill.metadata.frontmatter.missingEnd");
        }

        String yamlContent = trimmedContent.substring(firstDelimiterEnd + 1, secondDelimiterStart).trim();
        String body = trimmedContent.substring(secondDelimiterStart + FRONTMATTER_DELIMITER.length()).trim();

        Map<String, Object> frontmatter;
        try {
            frontmatter = parseFrontmatter(yamlContent);
        } catch (DomainBadRequestException e) {
            throw e;
        } catch (Exception e) {
            throw new DomainBadRequestException("error.skill.metadata.yaml.invalid", e.getMessage());
        }

        String name = extractRequiredField(frontmatter, "name");
        String description = extractRequiredField(frontmatter, "description");
        String version = extractOptionalField(frontmatter, "version");
        if (version == null) {
            version = extractNestedOptionalField(frontmatter, "metadata", "version");
        }
        if (version != null && !version.isBlank() && !VERSION_PATTERN.matcher(version).matches()) {
            throw new DomainBadRequestException("error.skill.metadata.version.invalid", version);
        }

        validateDisplayName(frontmatter);
        String shortDescription = extractNestedOptionalField(frontmatter, "metadata", "short-description");
        String overview = extractNestedOptionalField(frontmatter, "metadata", "overview");
        if (shortDescription != null && shortDescription.length() > 200) {
            throw new DomainBadRequestException("error.skill.metadata.shortDescription.tooLong", 200);
        }
        if (overview != null && overview.length() > maxOverviewLength) {
            throw new DomainBadRequestException("error.skill.metadata.overview.tooLong", maxOverviewLength);
        }
        return new SkillMetadata(name, description, version, body, frontmatter);
    }

    private void validateDisplayName(Map<String, Object> frontmatter) {
        if (!(frontmatter.get("metadata") instanceof Map<?, ?> metadata)) {
            return;
        }
        Object value = metadata.get("display-name");
        if (value == null) {
            return;
        }
        if (!(value instanceof String text)) {
            throw new DomainBadRequestException("error.skill.metadata.displayName.invalid");
        }
        if (text.strip().length() > 200) {
            throw new DomainBadRequestException("error.skill.metadata.displayName.tooLong", 200);
        }
    }

    private Map<String, Object> parseFrontmatter(String yamlContent) {
        try {
            LoaderOptions loaderOptions = new LoaderOptions();
            loaderOptions.setAllowDuplicateKeys(false);
            loaderOptions.setMaxAliasesForCollections(MAX_YAML_ALIASES);
            loaderOptions.setNestingDepthLimit(MAX_YAML_NESTING_DEPTH);
            loaderOptions.setCodePointLimit(MAX_YAML_CODE_POINTS);
            Yaml yaml = new Yaml(new SafeConstructor(loaderOptions));
            Object parsed = yaml.load(yamlContent);
            if (!(parsed instanceof Map)) {
                throw new DomainBadRequestException("error.skill.metadata.yaml.notMap");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) parsed;
            return map;
        } catch (DomainBadRequestException exception) {
            throw exception;
        } catch (Exception exception) {
            Map<String, Object> fallback = parseLooseFrontmatter(yamlContent);
            if (!fallback.isEmpty()) {
                return fallback;
            }
            throw exception;
        }
    }

    private Map<String, Object> parseLooseFrontmatter(String yamlContent) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String rawLine : yamlContent.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }

            int separatorIndex = line.indexOf(':');
            if (separatorIndex <= 0) {
                continue;
            }

            String key = line.substring(0, separatorIndex).trim();
            String value = line.substring(separatorIndex + 1).trim();
            if (key.isEmpty()) {
                continue;
            }

            values.put(key, stripWrappingQuotes(value));
        }
        return values;
    }

    private String stripWrappingQuotes(String value) {
        if (value.length() >= 2) {
            boolean wrappedInDoubleQuotes = value.startsWith("\"") && value.endsWith("\"");
            boolean wrappedInSingleQuotes = value.startsWith("'") && value.endsWith("'");
            if (wrappedInDoubleQuotes || wrappedInSingleQuotes) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private String extractRequiredField(Map<String, Object> frontmatter, String fieldName) {
        Object value = frontmatter.get(fieldName);
        if (value == null) {
            throw new DomainBadRequestException("error.skill.metadata.requiredField.missing", fieldName);
        }
        return value.toString();
    }

    private String extractOptionalField(Map<String, Object> frontmatter, String fieldName) {
        Object value = frontmatter.get(fieldName);
        return value == null ? null : value.toString();
    }

    private String extractNestedOptionalField(Map<String, Object> frontmatter, String objectFieldName, String fieldName) {
        Object nestedValue = frontmatter.get(objectFieldName);
        if (!(nestedValue instanceof Map<?, ?> nestedMap)) {
            return null;
        }
        Object value = nestedMap.get(fieldName);
        return value == null ? null : value.toString();
    }
}
