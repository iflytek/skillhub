package com.iflytek.skillhub.domain.skill.metadata;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SkillMetadataParserTest {

    private final SkillMetadataParser parser = new SkillMetadataParser();

    @Test
    void packageOverviewDoesNotIncludeOverridesOrBodyFallback() {
        SkillMetadata declared = parser.parse("---\nname: my-skill\ndescription: Original\nmetadata:\n  overview: '  Package overview  '\n---\nBody");
        assertEquals("Package overview", declared.packageOverview());
        assertEquals("Package overview", declared.withPresentation(null, "Web overview", null, 20000).packageOverview());
        for (Map<String, Object> frontmatter : java.util.List.of(Map.<String, Object>of(),
                Map.<String, Object>of("metadata", Map.of("overview", "   ")),
                Map.<String, Object>of("metadata", Map.of("overview", 123)),
                Map.<String, Object>of("metadata", "legacy"))) {
            SkillMetadata metadata = new SkillMetadata("my-skill", "Summary", "1.0.0", "Body", frontmatter);
            assertNull(metadata.packageOverview());
            assertEquals("Body", metadata.overview());
        }
        assertNull(new SkillMetadata("my-skill", "Summary", "1.0.0", "Body", null).packageOverview());
    }

    @Test
    void presentationOverridesAndPackageDefaultsRemainDistinct() {
        SkillMetadata source = parser.parse("---\nname: my-skill\ndescription: Original\nmetadata:\n  short-description: Package short\n  overview: Package overview\n---\nBody");
        assertEquals("Package short", source.shortDescription());
        assertEquals("Package overview", source.overview());
        assertNull(source.shortDescriptionOverride());
        assertNull(source.overviewOverride());
        assertEquals("Original", source.withPresentation(null, null, null, 20000).description());
        SkillMetadata reset = source.withPresentation("Web short", "Web overview", null, 20000)
                .withPresentation(null, null, null, 20000);
        assertNull(reset.shortDescriptionOverride());
        assertNull(reset.overviewOverride());
        assertEquals("Package short", reset.shortDescription());
        assertEquals("Package overview", reset.overview());
        SkillMetadata custom = source.withPresentation("  Web short  ", "  # Web overview  ", null, 20000);
        assertEquals("Web short", custom.shortDescription());
        assertEquals("# Web overview", custom.overview());
        assertEquals(source.frontmatter(), custom.frontmatter());
        assertThrows(DomainBadRequestException.class,
                () -> source.withPresentation("x".repeat(201), null, null, 20000));
        assertThrows(DomainBadRequestException.class,
                () -> source.withPresentation(null, "x".repeat(20001), null, 20000));
    }


    @Test
    void platformOverrideIsVersionedWithoutChangingFrontmatter() throws Exception {
        SkillMetadata source = parser.parse("---\nname: my-skill\ndescription: Test\nmetadata:\n  display-name: 包内标题\n---\nBody");
        SkillMetadata result = source.withDisplayNameOverride("  网页标题  ");
        assertEquals("网页标题", result.displayName());
        assertEquals(source.frontmatter(), result.frontmatter());
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals("网页标题", mapper.readValue(mapper.writeValueAsString(result), SkillMetadata.class).displayName());
        assertEquals("包内标题", source.withDisplayNameOverride("  ").displayName());
        assertThrows(DomainBadRequestException.class, () -> source.withDisplayNameOverride("中".repeat(201)));
        assertEquals("my-skill", mapper.readValue("{\"name\":\"my-skill\",\"frontmatter\":{}}", SkillMetadata.class).displayName());
    }

    @Test
    void parsesDisplayNameWithoutChangingPackageName() {
        SkillMetadata metadata = parser.parse("""
                ---
                name: example-skill
                description: An example skill for demonstration
                metadata:
                  version: "1.0.0"
                  display-name: "  示例技能  "
                ---
                Instructions
                """);

        assertEquals("示例技能", metadata.displayName());
        assertEquals("example-skill", metadata.name());
        assertEquals("1.0.0", metadata.version());
        assertEquals("示例技能", new com.fasterxml.jackson.databind.ObjectMapper()
                .convertValue(metadata, SkillMetadata.class).displayName());
    }

    @Test
    void fallsBackToPackageNameForMissingOrBlankDisplayName() {
        for (String extra : new String[] {"", "metadata: {}", "metadata:\n  display-name: null",
                "metadata:\n  display-name: '   '"}) {
            SkillMetadata metadata = parser.parse("---\nname: my-skill\ndescription: Test\n"
                    + extra + "\n---\nBody");
            assertEquals("my-skill", metadata.displayName());
        }
        assertEquals("old-skill", new SkillMetadata("old-skill", "Test", "1.0.0", "Body", null).displayName());
    }

    @Test
    void readsLegacyDisplayNameSnapshotsWithoutDiscardingRawValues() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        for (Object legacyValue : new Object[] {123, true, java.util.List.of("one", "two"),
                Map.of("label", "test"), "中".repeat(201)}) {
            String snapshot = mapper.writeValueAsString(Map.of(
                    "name", "old-skill", "description", "Historical summary",
                    "frontmatter", Map.of("metadata", Map.of("display-name", legacyValue))));

            SkillMetadata metadata = mapper.readValue(snapshot, SkillMetadata.class);

            assertEquals("old-skill", metadata.displayName());
            assertEquals(legacyValue,
                    ((Map<?, ?>) metadata.frontmatter().get("metadata")).get("display-name"));
            assertEquals(mapper.readTree(snapshot).get("frontmatter"),
                    mapper.readTree(mapper.writeValueAsString(metadata)).get("frontmatter"));
        }
    }

    @Test
    void rejectsNonStringDisplayNames() {
        for (String value : new String[] {"123", "true", "[one, two]", "{label: test}"}) {
            DomainBadRequestException error = assertThrows(DomainBadRequestException.class,
                    () -> parser.parse("---\nname: my-skill\ndescription: Test\nmetadata:\n  display-name: "
                            + value + "\n---\nBody"));
            assertEquals("error.skill.metadata.displayName.invalid", error.messageCode());
        }
    }

    @Test
    void validatesDisplayNameLengthBeforePublishing() {
        String template = "---\nname: my-skill\ndescription: Test\nmetadata:\n  display-name: %s\n---\nBody";
        assertEquals("中".repeat(200), parser.parse(template.formatted("中".repeat(200))).displayName());
        DomainBadRequestException error = assertThrows(DomainBadRequestException.class,
                () -> parser.parse(template.formatted("中".repeat(201))));
        assertEquals("error.skill.metadata.displayName.tooLong", error.messageCode());
    }

    @Test
    void testParseStandardFrontmatterAndBody() {
        String content = """
            ---
            name: test-skill
            description: A test skill
            version: 1.0.0
            ---
            # Test Skill

            This is the body content.
            """;

        SkillMetadata metadata = parser.parse(content);

        assertEquals("test-skill", metadata.name());
        assertEquals("A test skill", metadata.description());
        assertEquals("1.0.0", metadata.version());
        assertTrue(metadata.body().contains("# Test Skill"));
        assertTrue(metadata.body().contains("This is the body content."));
    }

    @Test
    void testExtensionFieldsPreservedInFrontmatter() {
        String content = """
            ---
            name: extended-skill
            description: Skill with extra fields
            version: 2.0.0
            author: John Doe
            tags:
              - ai
              - automation
            custom_field: custom_value
            ---
            Body content here.
            """;

        SkillMetadata metadata = parser.parse(content);

        assertEquals("extended-skill", metadata.name());
        assertEquals("Skill with extra fields", metadata.description());
        assertEquals("2.0.0", metadata.version());
        assertEquals("John Doe", metadata.frontmatter().get("author"));
        assertEquals("custom_value", metadata.frontmatter().get("custom_field"));
        assertNotNull(metadata.frontmatter().get("tags"));
    }

    @Test
    void testThrowsWhenNoFrontmatter() {
        String content = "# Just a markdown file without frontmatter";

        DomainBadRequestException exception = assertThrows(
            DomainBadRequestException.class,
            () -> parser.parse(content)
        );
        assertEquals("error.skill.metadata.frontmatter.missingStart", exception.messageCode());
    }

    @Test
    void testThrowsWhenMissingName() {
        String content = """
            ---
            description: Missing name field
            version: 1.0.0
            ---
            Body
            """;

        DomainBadRequestException exception = assertThrows(
            DomainBadRequestException.class,
            () -> parser.parse(content)
        );
        assertEquals("error.skill.metadata.requiredField.missing", exception.messageCode());
        assertEquals("name", exception.messageArgs()[0]);
    }

    @Test
    void testThrowsWhenMissingDescription() {
        String content = """
            ---
            name: test-skill
            version: 1.0.0
            ---
            Body
            """;

        DomainBadRequestException exception = assertThrows(
            DomainBadRequestException.class,
            () -> parser.parse(content)
        );
        assertEquals("error.skill.metadata.requiredField.missing", exception.messageCode());
        assertEquals("description", exception.messageArgs()[0]);
    }

    @Test
    void testAllowsMissingVersion() {
        String content = """
            ---
            name: test-skill
            description: Test description
            ---
            Body
            """;

        SkillMetadata metadata = parser.parse(content);

        assertEquals("test-skill", metadata.name());
        assertEquals("Test description", metadata.description());
        assertNull(metadata.version());
    }

    @Test
    void testUsesMetadataVersionWhenTopLevelVersionIsMissing() {
        String content = """
            ---
            name: agentguard
            description: Agent security guard
            metadata:
              author: GoPlusSecurity
              version: "1.1"
            ---
            Body
            """;

        SkillMetadata metadata = parser.parse(content);

        assertEquals("agentguard", metadata.name());
        assertEquals("Agent security guard", metadata.description());
        assertEquals("1.1", metadata.version());
    }

    @Test
    void testTopLevelVersionTakesPrecedenceOverMetadataVersion() {
        String content = """
            ---
            name: versioned-skill
            description: Prefer top-level version
            version: 2.0.0
            metadata:
              version: "1.1"
            ---
            Body
            """;

        SkillMetadata metadata = parser.parse(content);

        assertEquals("versioned-skill", metadata.name());
        assertEquals("Prefer top-level version", metadata.description());
        assertEquals("2.0.0", metadata.version());
    }

    @Test
    void testFallsBackToLooseFrontmatterParsingWhenYamlSyntaxIsNotStrict() {
        String content = """
            ---
            name: test-skill
            description: [unclosed bracket
            version: 1.0.0
            ---
            Body
            """;

        SkillMetadata metadata = parser.parse(content);

        assertEquals("test-skill", metadata.name());
        assertEquals("[unclosed bracket", metadata.description());
        assertEquals("1.0.0", metadata.version());
    }

    @Test
    void testAllowsColonInDescriptionWithoutStrictYamlQuoting() {
        String content = """
            ---
            name: clawdbot
            description: Send messages from Clawdbot via the discord tool: send messages, react, post or edit
            version: 1.0.0
            ---
            Body
            """;

        SkillMetadata metadata = parser.parse(content);

        assertEquals("clawdbot", metadata.name());
        assertEquals("Send messages from Clawdbot via the discord tool: send messages, react, post or edit", metadata.description());
        assertEquals("1.0.0", metadata.version());
    }

    @Test
    void testDoesNotInstantiateUnsafeGlobalYamlTags() {
        String content = """
            ---
            name: safe-skill
            description: Reject unsafe YAML object construction
            payload: !!java.util.Date []
            ---
            Body
            """;

        SkillMetadata metadata = parser.parse(content);

        assertEquals("!!java.util.Date []", metadata.frontmatter().get("payload"));
    }

    @Test
    void testThrowsWhenNoClosingDelimiter() {
        String content = """
            ---
            name: test-skill
            description: No closing delimiter
            version: 1.0.0
            """;

        DomainBadRequestException exception = assertThrows(
            DomainBadRequestException.class,
            () -> parser.parse(content)
        );
        assertEquals("error.skill.metadata.frontmatter.missingEnd", exception.messageCode());
    }

    @Test
    void configurableOverviewLimitAppliesAndConstructorRejectsOutOfRange() {
        assertThrows(DomainBadRequestException.class,
                () -> parser.parse(skillMdWithOverview("x".repeat(20_001))));
        assertNotNull(parser.parse(skillMdWithOverview("x".repeat(20_000))));

        SkillMetadataParser raised = new SkillMetadataParser(50_000);
        assertNotNull(raised.parse(skillMdWithOverview("x".repeat(30_000))));
        DomainBadRequestException tooLong = assertThrows(DomainBadRequestException.class,
                () -> raised.parse(skillMdWithOverview("x".repeat(50_001))));
        assertEquals("error.skill.metadata.overview.tooLong", tooLong.messageCode());

        assertThrows(IllegalArgumentException.class, () -> new SkillMetadataParser(0));
        assertThrows(IllegalArgumentException.class,
                () -> new SkillMetadataParser(SkillMetadataParser.MAX_OVERVIEW_LENGTH_CEILING + 1));
    }

    @Test
    void acceptsPortableVersionsBeyondStrictSemver() {
        for (String version : new String[] {
                "1.1", "v19.1", "2.0", "20261202.143000", "1.0.0", "rc-1+build.5"
        }) {
            SkillMetadata metadata = parser.parse(
                    "---\nname: my-skill\ndescription: Test\nversion: \"" + version + "\"\n---\nBody");
            assertEquals(version, metadata.version(), "version should be accepted: " + version);
        }
    }

    @Test
    void rejectsInvalidVersionCharacters() {
        for (String version : new String[] {
                "not-a-version with spaces", "bad/version", "a b", "contains#hash", ""
        }) {
            if (version.isBlank()) {
                continue; // blank version falls back to auto-generated version downstream
            }
            DomainBadRequestException exception = assertThrows(
                    DomainBadRequestException.class,
                    () -> parser.parse(
                            "---\nname: my-skill\ndescription: Test\nversion: \"" + version + "\"\n---\nBody"),
                    "version should be rejected: [" + version + "]");
            assertEquals("error.skill.metadata.version.invalid", exception.messageCode());
        }
    }

    private static String skillMdWithOverview(String overview) {
        return "---\nname: my-skill\ndescription: Original\nmetadata:\n  overview: '" + overview + "'\n---\nBody";
    }
}
