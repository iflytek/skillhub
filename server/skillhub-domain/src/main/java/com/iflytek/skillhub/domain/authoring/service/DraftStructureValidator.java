package com.iflytek.skillhub.domain.authoring.service;

import com.iflytek.skillhub.domain.authoring.FixSuggestion;
import com.iflytek.skillhub.domain.authoring.FilePatch;
import com.iflytek.skillhub.domain.authoring.validation.FindingDraft;
import com.iflytek.skillhub.domain.authoring.validation.ValidationLayer;
import com.iflytek.skillhub.domain.shared.exception.LocalizedDomainException;
import com.iflytek.skillhub.domain.skill.metadata.ComplianceMetadataService;
import com.iflytek.skillhub.domain.skill.metadata.SkillMetadataParser;
import com.iflytek.skillhub.domain.skill.validation.PackageEntry;
import com.iflytek.skillhub.domain.skill.validation.SkillPackagePolicy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * The STRUCTURE validation layer: package layout, SKILL.md frontmatter, file limits,
 * and content/extension consistency. Mirrors the checks of the publish-time
 * {@code SkillPackageValidator} rule by rule, but reports structured findings with
 * machine-applicable fix suggestions instead of opaque error strings.
 *
 * <p>Package limits and path rules come from the shared {@link SkillPackagePolicy},
 * so draft-time and publish-time rules cannot drift.
 */
@Service
public class DraftStructureValidator {

    private static final Pattern FENCE_PATTERN = Pattern.compile("^\\s{0,3}(`{3,}|~{3,}).*$");
    private static final Pattern MARKDOWN_LINK_PATTERN = Pattern.compile("!?\\[[^\\]]*]\\(([^)\\r\\n]+)\\)");
    private static final Pattern INLINE_CODE_PATTERN = Pattern.compile("`([^`\\r\\n]+)`");
    private static final Pattern RESOURCE_CODE_PATH_PATTERN = Pattern.compile(
            "^(?:\\./)?(?:references|scripts|assets)/(?:[^\\s\"'()<>?*{}]+)?$");
    private static final Pattern YAML_LINE_PATTERN = Pattern.compile("line\\s+(\\d+)");

    private final SkillMetadataParser metadataParser;
    private final ComplianceMetadataService complianceMetadataService;
    private final SkillScaffoldGenerator scaffoldGenerator;

    public DraftStructureValidator(SkillMetadataParser metadataParser,
                                   SkillScaffoldGenerator scaffoldGenerator) {
        this.metadataParser = metadataParser;
        this.complianceMetadataService = new ComplianceMetadataService();
        this.scaffoldGenerator = scaffoldGenerator;
    }

    public record StructureReport(List<FindingDraft> findings, boolean skillMdPresent) {

        public boolean hasErrors() {
            return findings.stream().anyMatch(finding -> finding.severity()
                    == com.iflytek.skillhub.domain.authoring.validation.FindingSeverity.ERROR);
        }
    }

    /**
     * @param draftName   draft name, used to build fix suggestions (e.g. missing SKILL.md)
     * @param requirement original requirement text, reused in scaffold suggestions
     */
    public StructureReport validate(String draftName, String requirement, List<PackageEntry> entries) {
        List<FindingDraft> findings = new ArrayList<>();
        Set<String> normalizedPaths = new HashSet<>();
        PackageEntry skillMd = null;
        long totalSize = 0;

        for (PackageEntry entry : entries) {
            String normalizedPath;
            try {
                normalizedPath = SkillPackagePolicy.normalizeEntryPath(entry.path());
            } catch (IllegalArgumentException exception) {
                findings.add(FindingDraft.error(ValidationLayer.STRUCTURE, "PATH_INVALID",
                        entry.path(), exception.getMessage(), null));
                continue;
            }
            normalizedPath = SkillPackagePolicy.canonicalizeSkillMdPath(normalizedPath);

            if (!normalizedPaths.add(normalizedPath)) {
                findings.add(FindingDraft.error(ValidationLayer.STRUCTURE, "PATH_DUPLICATE",
                        normalizedPath, "Duplicate file path: " + normalizedPath, null));
            }
            if (!SkillPackagePolicy.hasAllowedExtension(normalizedPath)) {
                findings.add(FindingDraft.warning(ValidationLayer.STRUCTURE, "EXTENSION_DISALLOWED",
                        normalizedPath, "Disallowed file extension: " + normalizedPath));
            }
            String contentMismatch = SkillPackagePolicy.validateContentMatchesExtension(
                    normalizedPath, entry.content());
            if (contentMismatch != null) {
                findings.add(FindingDraft.error(ValidationLayer.STRUCTURE, "CONTENT_MISMATCH",
                        normalizedPath, contentMismatch, null));
            }
            if (entry.size() > SkillPackagePolicy.MAX_SINGLE_FILE_SIZE) {
                findings.add(FindingDraft.error(ValidationLayer.STRUCTURE, "FILE_TOO_LARGE",
                        normalizedPath, "File too large: " + normalizedPath + " ("
                                + entry.size() + " bytes, max " + SkillPackagePolicy.MAX_SINGLE_FILE_SIZE + ")",
                        null));
            }
            if (SkillPackagePolicy.SKILL_MD_PATH.equals(normalizedPath) && skillMd == null) {
                skillMd = entry;
            }
            totalSize += entry.size();
        }

        if (entries.size() > SkillPackagePolicy.MAX_FILE_COUNT) {
            findings.add(FindingDraft.error(ValidationLayer.STRUCTURE, "FILE_COUNT_EXCEEDED", null,
                    "Too many files: " + entries.size() + " (max " + SkillPackagePolicy.MAX_FILE_COUNT + ")",
                    null));
        }
        if (totalSize > SkillPackagePolicy.MAX_TOTAL_PACKAGE_SIZE) {
            findings.add(FindingDraft.error(ValidationLayer.STRUCTURE, "PACKAGE_TOO_LARGE", null,
                    "Package too large: " + totalSize + " bytes (max "
                            + SkillPackagePolicy.MAX_TOTAL_PACKAGE_SIZE + ")", null));
        }

        if (skillMd == null) {
            String scaffold = scaffoldGenerator.generateSkillMd(draftName, requirement);
            findings.add(FindingDraft.error(ValidationLayer.STRUCTURE, "SKILL_MD_MISSING", null,
                    "Missing required file: SKILL.md at root",
                    new FixSuggestion("Create an initial SKILL.md scaffold",
                            List.of(new FilePatch(SkillPackagePolicy.SKILL_MD_PATH, null, null, scaffold)))));
            return new StructureReport(findings, false);
        }

        String skillMdContent = new String(skillMd.content(), StandardCharsets.UTF_8);
        try {
            var metadata = metadataParser.parse(skillMdContent);
            findings.addAll(complianceFindings(metadata.frontmatter(), entries));
        } catch (LocalizedDomainException exception) {
            findings.add(frontmatterFinding(exception, skillMdContent, draftName));
        }
        findings.addAll(resourceReferenceFindings(skillMdContent, normalizedPaths));

        return new StructureReport(findings, true);
    }

    /**
     * Inspects the Markdown body of SKILL.md (skipping frontmatter and fenced code
     * blocks) for relative resource references. Explicit Markdown links pointing to
     * missing files are reported as errors; bare inline-code paths under the protocol
     * resource directories (references/, scripts/, assets/) are reported as warnings.
     * Escaping or absolute paths are always errors.
     */
    private List<FindingDraft> resourceReferenceFindings(String skillMdContent,
                                                         Set<String> normalizedPaths) {
        List<FindingDraft> findings = new ArrayList<>();
        String[] lines = skillMdContent.split("\\r?\\n", -1);
        int startLineIndex = skipFrontmatter(lines);

        char activeFenceChar = 0;
        int activeFenceLen = 0;

        for (int i = startLineIndex; i < lines.length; i++) {
            String line = lines[i];
            int lineNumber = i + 1;

            Matcher fenceMatcher = FENCE_PATTERN.matcher(line);
            if (fenceMatcher.matches()) {
                String marker = fenceMatcher.group(1);
                char markerChar = marker.charAt(0);
                if (activeFenceChar == 0) {
                    activeFenceChar = markerChar;
                    activeFenceLen = marker.length();
                } else if (markerChar == activeFenceChar && marker.length() >= activeFenceLen
                        && line.trim().equals(marker)) {
                    activeFenceChar = 0;
                    activeFenceLen = 0;
                }
                continue;
            }
            if (activeFenceChar != 0) {
                continue;
            }

            Set<String> checkedOnLine = new LinkedHashSet<>();

            Matcher linkMatcher = MARKDOWN_LINK_PATTERN.matcher(line);
            while (linkMatcher.find()) {
                String rawTarget = extractLinkTarget(linkMatcher.group(1));
                if (rawTarget == null || !checkedOnLine.add(rawTarget)) {
                    continue;
                }
                FindingDraft finding = validateResourceTarget(
                        rawTarget, lineNumber, normalizedPaths, true);
                if (finding != null) {
                    findings.add(finding);
                }
            }

            // Strip Markdown link targets before scanning inline code spans on the same line.
            String lineWithoutLinks = MARKDOWN_LINK_PATTERN.matcher(line).replaceAll("");
            Matcher codeMatcher = INLINE_CODE_PATTERN.matcher(lineWithoutLinks);
            while (codeMatcher.find()) {
                String candidate = codeMatcher.group(1).trim();
                if (!RESOURCE_CODE_PATH_PATTERN.matcher(candidate).matches()) {
                    continue;
                }
                if (!checkedOnLine.add(candidate)) {
                    continue;
                }
                FindingDraft finding = validateResourceTarget(
                        candidate, lineNumber, normalizedPaths, false);
                if (finding != null) {
                    findings.add(finding);
                }
            }
        }
        return findings;
    }

    private int skipFrontmatter(String[] lines) {
        if (lines.length == 0 || !lines[0].trim().equals("---")) {
            return 0;
        }
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].trim().equals("---")) {
                return i + 1;
            }
        }
        return lines.length;
    }

    private String extractLinkTarget(String rawDestination) {
        if (rawDestination == null) {
            return null;
        }
        String trimmed = rawDestination.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.startsWith("<")) {
            int close = trimmed.indexOf('>');
            if (close <= 1) {
                return null;
            }
            trimmed = trimmed.substring(1, close).trim();
        } else {
            int space = trimmed.indexOf(' ');
            if (space > 0) {
                trimmed = trimmed.substring(0, space).trim();
            }
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    private FindingDraft validateResourceTarget(String rawTarget, int lineNumber,
                                                Set<String> normalizedPaths,
                                                boolean isMarkdownLink) {
        String lower = rawTarget.toLowerCase();
        if (rawTarget.startsWith("#")
                || lower.startsWith("http://")
                || lower.startsWith("https://")
                || lower.startsWith("mailto:")
                || lower.startsWith("tel:")
                || lower.startsWith("data:")
                || lower.startsWith("javascript:")) {
            return null;
        }
        // Ignore obvious template placeholders (e.g. references/<name>.md, scripts/${file}).
        if (rawTarget.contains("<") || rawTarget.contains(">")
                || rawTarget.contains("{") || rawTarget.contains("}")
                || rawTarget.contains("*") || rawTarget.contains("$")
                || rawTarget.endsWith("...")) {
            return null;
        }

        String pathPart = stripQueryAndFragment(rawTarget);
        if (pathPart.isEmpty()) {
            return null;
        }

        String location = "line:" + lineNumber;
        if (pathPart.startsWith("/") || pathPart.contains("\\") || containsParentTraversal(pathPart)) {
            return FindingDraft.errorAt(ValidationLayer.STRUCTURE, "RESOURCE_REF_INVALID",
                    SkillPackagePolicy.SKILL_MD_PATH, location,
                    "SKILL.md references an invalid resource path: " + rawTarget, null);
        }

        String candidate = pathPart;
        while (candidate.startsWith("./")) {
            candidate = candidate.substring(2);
        }
        if (candidate.isEmpty()) {
            return null;
        }

        boolean isDirectoryRef = candidate.endsWith("/");
        if (isDirectoryRef) {
            String dirWithoutSlash = candidate.substring(0, candidate.length() - 1);
            String normalizedDir;
            try {
                normalizedDir = SkillPackagePolicy.normalizeEntryPath(dirWithoutSlash) + "/";
            } catch (IllegalArgumentException exception) {
                return FindingDraft.errorAt(ValidationLayer.STRUCTURE, "RESOURCE_REF_INVALID",
                        SkillPackagePolicy.SKILL_MD_PATH, location,
                        "SKILL.md references an invalid resource path: " + rawTarget, null);
            }
            boolean exists = normalizedPaths.stream().anyMatch(path -> path.startsWith(normalizedDir));
            if (exists) {
                return null;
            }
            String message = "SKILL.md references missing resource directory: " + normalizedDir;
            return isMarkdownLink
                    ? FindingDraft.errorAt(ValidationLayer.STRUCTURE, "RESOURCE_REF_MISSING",
                            SkillPackagePolicy.SKILL_MD_PATH, location, message, null)
                    : FindingDraft.warningAt(ValidationLayer.STRUCTURE, "RESOURCE_REF_MISSING",
                            SkillPackagePolicy.SKILL_MD_PATH, location, message);
        }

        String normalizedTarget;
        try {
            normalizedTarget = SkillPackagePolicy.canonicalizeSkillMdPath(
                    SkillPackagePolicy.normalizeEntryPath(candidate));
        } catch (IllegalArgumentException exception) {
            return FindingDraft.errorAt(ValidationLayer.STRUCTURE, "RESOURCE_REF_INVALID",
                    SkillPackagePolicy.SKILL_MD_PATH, location,
                    "SKILL.md references an invalid resource path: " + rawTarget, null);
        }

        if (normalizedPaths.contains(normalizedTarget)) {
            return null;
        }
        String message = "SKILL.md references missing resource file: " + normalizedTarget;
        return isMarkdownLink
                ? FindingDraft.errorAt(ValidationLayer.STRUCTURE, "RESOURCE_REF_MISSING",
                        SkillPackagePolicy.SKILL_MD_PATH, location, message, null)
                : FindingDraft.warningAt(ValidationLayer.STRUCTURE, "RESOURCE_REF_MISSING",
                        SkillPackagePolicy.SKILL_MD_PATH, location, message);
    }

    private String stripQueryAndFragment(String target) {
        int cut = target.length();
        int hash = target.indexOf('#');
        if (hash >= 0 && hash < cut) {
            cut = hash;
        }
        int query = target.indexOf('?');
        if (query >= 0 && query < cut) {
            cut = query;
        }
        return target.substring(0, cut);
    }

    private boolean containsParentTraversal(String path) {
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private List<FindingDraft> complianceFindings(Map<String, Object> frontmatter,
                                                  List<PackageEntry> entries) {
        List<FindingDraft> findings = new ArrayList<>();
        for (String problem : complianceMetadataService.validate(frontmatter, entries)) {
            findings.add(FindingDraft.error(ValidationLayer.STRUCTURE, "COMPLIANCE_INVALID",
                    SkillPackagePolicy.SKILL_MD_PATH, problem, null));
        }
        return findings;
    }

    private FindingDraft frontmatterFinding(LocalizedDomainException exception,
                                            String skillMdContent, String draftName) {
        return switch (exception.messageCode()) {
            case "error.skill.metadata.requiredField.missing" -> {
                String field = String.valueOf(exception.messageArgs()[0]);
                String replacement = insertFrontmatterField(skillMdContent, field,
                        suggestionValue(field, draftName));
                yield FindingDraft.errorAt(ValidationLayer.STRUCTURE, "FRONTMATTER_FIELD_MISSING",
                        SkillPackagePolicy.SKILL_MD_PATH, "line:1",
                        "SKILL.md frontmatter is missing required field: " + field,
                        new FixSuggestion("Add required field '" + field + "'",
                                List.of(new FilePatch(SkillPackagePolicy.SKILL_MD_PATH,
                                        sha256Hex(skillMdContent),
                                        skillMdContent, replacement))));
            }
            case "error.skill.metadata.frontmatter.missingStart" -> FindingDraft.errorAt(
                    ValidationLayer.STRUCTURE, "FRONTMATTER_MISSING_START",
                    SkillPackagePolicy.SKILL_MD_PATH, "line:1",
                    "SKILL.md must start with a '---' frontmatter block", null);
            case "error.skill.metadata.frontmatter.missingEnd" -> FindingDraft.errorAt(
                    ValidationLayer.STRUCTURE, "FRONTMATTER_MISSING_END",
                    SkillPackagePolicy.SKILL_MD_PATH, "line:1",
                    "SKILL.md frontmatter is missing the closing '---' marker", null);
            case "error.skill.metadata.frontmatter.missingContent" -> FindingDraft.errorAt(
                    ValidationLayer.STRUCTURE, "FRONTMATTER_EMPTY",
                    SkillPackagePolicy.SKILL_MD_PATH, "line:1",
                    "SKILL.md frontmatter is empty", null);
            case "error.skill.metadata.yaml.notMap" -> FindingDraft.errorAt(
                    ValidationLayer.STRUCTURE, "FRONTMATTER_NOT_MAP",
                    SkillPackagePolicy.SKILL_MD_PATH, "line:2",
                    "SKILL.md frontmatter must be a YAML object", null);
            case "error.skill.metadata.yaml.invalid" -> {
                String detail = exception.messageArgs().length > 0
                        ? String.valueOf(exception.messageArgs()[0])
                        : "";
                yield FindingDraft.errorAt(
                        ValidationLayer.STRUCTURE, "FRONTMATTER_YAML_INVALID",
                        SkillPackagePolicy.SKILL_MD_PATH, extractYamlLocation(detail),
                        "SKILL.md frontmatter has invalid YAML: " + detail,
                        null);
            }
            default -> FindingDraft.errorAt(ValidationLayer.STRUCTURE, "FRONTMATTER_INVALID",
                    SkillPackagePolicy.SKILL_MD_PATH, "line:1", exception.messageCode(), null);
        };
    }

    private String extractYamlLocation(String detail) {
        if (detail != null) {
            Matcher matcher = YAML_LINE_PATTERN.matcher(detail);
            if (matcher.find()) {
                try {
                    int yamlLine = Integer.parseInt(matcher.group(1));
                    // Frontmatter body begins on line 2 (right after opening '---').
                    return "line:" + (yamlLine + 1);
                } catch (NumberFormatException ignored) {
                    // fall through
                }
            }
        }
        return "line:1";
    }

    private String suggestionValue(String field, String draftName) {
        return switch (field) {
            case "name" -> draftName == null ? "my-skill" : draftName;
            case "description" -> "TODO: describe what this skill does";
            default -> "TODO";
        };
    }

    /** Inserts {@code field: value} as the first line inside the frontmatter block. */
    private String insertFrontmatterField(String content, String field, String value) {
        String[] lines = content.split("\n", -1);
        if (lines.length == 0 || !lines[0].trim().equals("---")) {
            return "---\n" + field + ": " + value + "\n---\n" + content;
        }
        StringBuilder rebuilt = new StringBuilder();
        rebuilt.append(lines[0]).append('\n');
        rebuilt.append(field).append(": ").append(value).append('\n');
        for (int i = 1; i < lines.length; i++) {
            rebuilt.append(lines[i]);
            if (i < lines.length - 1) {
                rebuilt.append('\n');
            }
        }
        return rebuilt.toString();
    }

    private static String sha256Hex(String content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable", exception);
        }
    }
}
