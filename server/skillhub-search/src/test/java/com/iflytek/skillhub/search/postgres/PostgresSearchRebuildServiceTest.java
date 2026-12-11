package com.iflytek.skillhub.search.postgres;

import com.iflytek.skillhub.domain.label.LabelDefinition;
import com.iflytek.skillhub.domain.label.LabelDefinitionRepository;
import com.iflytek.skillhub.domain.label.LabelTranslation;
import com.iflytek.skillhub.domain.label.LabelTranslationRepository;
import com.iflytek.skillhub.domain.label.LabelType;
import com.iflytek.skillhub.domain.label.SkillLabel;
import com.iflytek.skillhub.domain.label.SkillLabelRepository;
import com.iflytek.skillhub.domain.namespace.Namespace;
import com.iflytek.skillhub.domain.namespace.NamespaceRepository;
import com.iflytek.skillhub.domain.skill.Skill;
import com.iflytek.skillhub.domain.skill.SkillRepository;
import com.iflytek.skillhub.domain.skill.SkillVersion;
import com.iflytek.skillhub.domain.skill.SkillVersionRepository;
import com.iflytek.skillhub.domain.skill.SkillVisibility;
import com.iflytek.skillhub.search.SearchIndexService;
import com.iflytek.skillhub.search.SearchTextTokenizer;
import com.iflytek.skillhub.search.SkillSearchDocument;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PostgresSearchRebuildServiceTest {

    @Test
    void rebuildBySkill_indexesEffectiveSummaryAndOriginalDescriptionButNotOverview() {
        SkillRepository skills = mock(SkillRepository.class);
        NamespaceRepository namespaces = mock(NamespaceRepository.class);
        SkillVersionRepository versions = mock(SkillVersionRepository.class);
        SearchIndexService index = mock(SearchIndexService.class);
        Skill skill = new Skill(7L, "slug", "owner", SkillVisibility.PUBLIC);
        skill.setDisplayName("Custom title");
        skill.setSummary("Custom short");
        skill.setLatestVersionId(99L);
        SkillVersion version = new SkillVersion(1L, "1.0.0", "owner");
        version.setParsedMetadataJson("""
                {"description":"Original package description","frontmatter":
                  {"metadata":{"overview":"Private detail-only text"}}}
                """);
        when(skills.findById(7L)).thenReturn(Optional.of(skill));
        when(namespaces.findById(7L)).thenReturn(Optional.of(new Namespace("team", "Team", "owner")));
        when(versions.findById(99L)).thenReturn(Optional.of(version));
        newService(skills, namespaces, versions, index).rebuildBySkill(7L);
        ArgumentCaptor<SkillSearchDocument> captor = ArgumentCaptor.forClass(SkillSearchDocument.class);
        verify(index).index(captor.capture());
        assertThat(captor.getValue().searchText()).contains("Custom title", "Custom short", "Original package description")
                .doesNotContain("Private detail-only text");
    }

    @Test
    void rebuildBySkill_shouldIndexFrontmatterFieldsAndKeywordsWithoutBody() {
        SkillRepository skillRepository = mock(SkillRepository.class);
        NamespaceRepository namespaceRepository = mock(NamespaceRepository.class);
        SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);
        SearchIndexService searchIndexService = mock(SearchIndexService.class);

        Skill skill = new Skill(7L, "smart-agent", "owner-1", SkillVisibility.PUBLIC);
        skill.setDisplayName("Smart Agent");
        skill.setSummary("Builds workflows");
        skill.setLatestVersionId(99L);

        Namespace namespace = new Namespace("team-ai", "Team AI", "owner-1");

        SkillVersion version = new SkillVersion(1L, "1.2.0", "owner-1");
        version.setParsedMetadataJson("""
                {
                  "name": "Smart Agent",
                  "description": "Builds workflows",
                  "version": "1.2.0",
                  "body": "# ignored",
                  "frontmatter": {
                    "name": "Smart Agent",
                    "description": "Builds workflows",
                    "version": "1.2.0",
                    "author": "Jane Doe",
                    "tags": ["automation", "agentic"],
                    "keywords": ["workflow", "assistant"],
                    "x-astron-discovery-examples": ["Convert the meeting notes into a checklist"],
                    "config": {
                      "provider": "openai"
                    }
                  }
                }
                """);

        when(skillRepository.findById(1L)).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(7L)).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findById(99L)).thenReturn(Optional.of(version));

        PostgresSearchRebuildService service = newService(
                skillRepository,
                namespaceRepository,
                skillVersionRepository,
                searchIndexService
        );

        service.rebuildBySkill(1L);

        ArgumentCaptor<SkillSearchDocument> captor = ArgumentCaptor.forClass(SkillSearchDocument.class);
        verify(searchIndexService).index(captor.capture());

        SkillSearchDocument document = captor.getValue();
        assertThat(document.title()).isEqualTo("Smart Agent");
        assertThat(document.summary()).isEqualTo("Builds workflows");
        assertThat(document.keywords()).contains("agentic");
        assertThat(document.keywords()).contains("assistant");
        assertThat(document.keywords()).contains("automation");
        assertThat(document.keywords()).contains("workflow");
        assertThat(document.searchText()).contains("smart-agent");
        assertThat(document.searchText()).contains("Builds workflows");
        assertThat(document.searchText()).contains("author");
        assertThat(document.searchText()).contains("Jane Doe");
        assertThat(document.searchText()).contains("config");
        assertThat(document.searchText()).contains("provider");
        assertThat(document.searchText()).contains("openai");
        assertThat(document.searchText()).doesNotContain("agentic");
        assertThat(document.searchText()).doesNotContain("assistant");
        assertThat(document.searchText()).doesNotContain("# ignored");
        assertThat(document.searchText()).doesNotContain("x-astron-discovery-examples", "Convert the meeting notes");
    }

    @Test
    void rebuildBySkill_shouldUseLatestVersionMetadataWhenPublishedVersionAdvances() {
        SkillRepository skillRepository = mock(SkillRepository.class);
        NamespaceRepository namespaceRepository = mock(NamespaceRepository.class);
        SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);
        SearchIndexService searchIndexService = mock(SearchIndexService.class);

        Skill skill = new Skill(7L, "smart-agent", "owner-1", SkillVisibility.PUBLIC);
        skill.setDisplayName("Smart Agent");
        skill.setSummary("Builds workflows");
        skill.setLatestVersionId(100L);

        Namespace namespace = new Namespace("team-ai", "Team AI", "owner-1");

        SkillVersion latestVersion = new SkillVersion(1L, "1.3.0", "owner-1");
        latestVersion.setParsedMetadataJson("""
                {
                  "name": "Smart Agent",
                  "description": "Builds workflows",
                  "version": "1.3.0",
                  "frontmatter": {
                    "tags": ["中文搜索"],
                    "keywords": ["智能体"],
                    "maintainer": "新版维护者"
                  }
                }
                """);

        when(skillRepository.findById(1L)).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(7L)).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findById(100L)).thenReturn(Optional.of(latestVersion));

        PostgresSearchRebuildService service = newService(
                skillRepository,
                namespaceRepository,
                skillVersionRepository,
                searchIndexService
        );

        service.rebuildBySkill(1L);

        ArgumentCaptor<SkillSearchDocument> captor = ArgumentCaptor.forClass(SkillSearchDocument.class);
        verify(searchIndexService).index(captor.capture());

        SkillSearchDocument document = captor.getValue();
        assertThat(document.keywords()).contains("中文搜索");
        assertThat(document.keywords()).contains("中文");
        assertThat(document.keywords()).contains("搜索");
        assertThat(document.keywords()).contains("智能体");
        assertThat(document.searchText()).contains("smart-agent");
        assertThat(document.searchText()).contains("Builds workflows");
        assertThat(document.searchText()).contains("maintainer");
        assertThat(document.searchText()).contains("新版维护者");
        assertThat(document.searchText()).doesNotContain("中文搜索");
        assertThat(document.searchText()).doesNotContain("智能体");
    }

    @Test
    void rebuildBySkill_shouldAppendComplianceSnapshotMappingsIntoSearchDocument() {
        SkillRepository skillRepository = mock(SkillRepository.class);
        NamespaceRepository namespaceRepository = mock(NamespaceRepository.class);
        SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);
        SearchIndexService searchIndexService = mock(SearchIndexService.class);

        Skill skill = new Skill(7L, "terminal-agent", "owner-1", SkillVisibility.PUBLIC);
        skill.setDisplayName("Terminal Agent");
        skill.setSummary("Runs shell workflows safely");
        skill.setLatestVersionId(104L);

        Namespace namespace = new Namespace("team-ai", "Team AI", "owner-1");
        SkillVersion version = new SkillVersion(1L, "1.7.0", "owner-1");
        version.setParsedMetadataJson("""
                {
                  "frontmatter": {
                    "keywords": ["shell"]
                  },
                  "complianceSnapshot": {
                    "schemaVersion": "1",
                    "digest": "sha256:abc123",
                    "items": [
                      {
                        "standard": "mitre-attack",
                        "version": "15",
                        "controlId": "T1059",
                        "title": "Command and Scripting Interpreter",
                        "evidence": [
                          {
                            "type": "packaged-file",
                            "path": "docs/security.md",
                            "sha256": "sha256:def456"
                          }
                        ]
                      }
                    ]
                  }
                }
                """);

        when(skillRepository.findById(1L)).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(7L)).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findById(104L)).thenReturn(Optional.of(version));

        PostgresSearchRebuildService service = newService(
                skillRepository,
                namespaceRepository,
                skillVersionRepository,
                searchIndexService
        );

        service.rebuildBySkill(1L);

        ArgumentCaptor<SkillSearchDocument> captor = ArgumentCaptor.forClass(SkillSearchDocument.class);
        verify(searchIndexService).index(captor.capture());

        SkillSearchDocument document = captor.getValue();
        assertThat(document.keywords()).contains("shell");
        assertThat(document.keywords()).contains("mitre-attack");
        assertThat(document.keywords()).contains("T1059");
        assertThat(document.keywords()).contains("Command and Scripting Interpreter");
        assertThat(document.searchText()).contains("mitre-attack");
        assertThat(document.searchText()).contains("T1059");
        assertThat(document.searchText()).contains("Command and Scripting Interpreter");
        assertThat(document.searchText()).doesNotContain("docs/security.md");
        assertThat(document.searchText()).doesNotContain("sha256:def456");
    }

    @Test
    void rebuildBySkill_shouldIgnoreNullFrontmatterValues() {
        SkillRepository skillRepository = mock(SkillRepository.class);
        NamespaceRepository namespaceRepository = mock(NamespaceRepository.class);
        SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);
        SearchIndexService searchIndexService = mock(SearchIndexService.class);

        Skill skill = new Skill(7L, "smart-agent", "owner-1", SkillVisibility.PUBLIC);
        skill.setDisplayName("Smart Agent");
        skill.setSummary("Builds workflows");
        skill.setLatestVersionId(101L);

        Namespace namespace = new Namespace("team-ai", "Team AI", "owner-1");

        SkillVersion version = new SkillVersion(1L, "1.4.0", "owner-1");
        version.setParsedMetadataJson("""
                {
                  "name": "Smart Agent",
                  "description": "Builds workflows",
                  "version": "1.4.0",
                  "frontmatter": {
                    "tags": ["automation"],
                    "maintainer": null,
                    "config": {
                      "provider": "openai",
                      "region": null
                    }
                  }
                }
                """);

        when(skillRepository.findById(1L)).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(7L)).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findById(101L)).thenReturn(Optional.of(version));

        PostgresSearchRebuildService service = newService(
                skillRepository,
                namespaceRepository,
                skillVersionRepository,
                searchIndexService
        );

        service.rebuildBySkill(1L);

        ArgumentCaptor<SkillSearchDocument> captor = ArgumentCaptor.forClass(SkillSearchDocument.class);
        verify(searchIndexService).index(captor.capture());

        SkillSearchDocument document = captor.getValue();
        assertThat(document.keywords()).contains("automation");
        assertThat(document.searchText()).contains("smart-agent");
        assertThat(document.searchText()).contains("Builds workflows");
        assertThat(document.searchText()).contains("config");
        assertThat(document.searchText()).contains("provider");
        assertThat(document.searchText()).contains("openai");
        assertThat(document.searchText()).doesNotContain("maintainer");
        assertThat(document.searchText()).doesNotContain("automation");
        assertThat(document.searchText()).doesNotContain("region null");
    }

    @Test
    void rebuildBySkill_shouldKeepChineseSummarySearchableThroughSearchText() {
        SkillRepository skillRepository = mock(SkillRepository.class);
        NamespaceRepository namespaceRepository = mock(NamespaceRepository.class);
        SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);
        SearchIndexService searchIndexService = mock(SearchIndexService.class);

        Skill skill = new Skill(7L, "smart-agent", "owner-1", SkillVisibility.PUBLIC);
        skill.setDisplayName("Smart Agent");
        skill.setSummary("支持中文描述搜索");
        skill.setLatestVersionId(102L);

        Namespace namespace = new Namespace("team-ai", "Team AI", "owner-1");
        SkillVersion version = new SkillVersion(1L, "1.5.0", "owner-1");
        version.setParsedMetadataJson("""
                {
                  "name": "Smart Agent",
                  "description": "支持中文描述搜索",
                  "version": "1.5.0",
                  "frontmatter": {
                    "author": "Jane Doe"
                  }
                }
                """);

        when(skillRepository.findById(1L)).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(7L)).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findById(102L)).thenReturn(Optional.of(version));

        PostgresSearchRebuildService service = newService(
                skillRepository,
                namespaceRepository,
                skillVersionRepository,
                searchIndexService
        );

        service.rebuildBySkill(1L);

        ArgumentCaptor<SkillSearchDocument> captor = ArgumentCaptor.forClass(SkillSearchDocument.class);
        verify(searchIndexService).index(captor.capture());

        SkillSearchDocument document = captor.getValue();
        assertThat(document.searchText()).contains("支持中文描述搜索");
        assertThat(document.searchText()).contains("中文");
        assertThat(document.searchText()).contains("描述");
        assertThat(document.searchText()).contains("搜索");
    }

    @Test
    void rebuildBySkill_shouldAppendLabelTranslationsIntoKeywords() {
        SkillRepository skillRepository = mock(SkillRepository.class);
        NamespaceRepository namespaceRepository = mock(NamespaceRepository.class);
        SkillVersionRepository skillVersionRepository = mock(SkillVersionRepository.class);
        LabelDefinitionRepository labelDefinitionRepository = mock(LabelDefinitionRepository.class);
        LabelTranslationRepository labelTranslationRepository = mock(LabelTranslationRepository.class);
        SkillLabelRepository skillLabelRepository = mock(SkillLabelRepository.class);
        SearchIndexService searchIndexService = mock(SearchIndexService.class);

        Skill skill = new Skill(7L, "smart-agent", "owner-1", SkillVisibility.PUBLIC);
        setField(skill, "id", 1L);
        skill.setDisplayName("Smart Agent");
        skill.setSummary("Builds workflows");
        skill.setLatestVersionId(103L);

        Namespace namespace = new Namespace("team-ai", "Team AI", "owner-1");
        SkillVersion version = new SkillVersion(1L, "1.6.0", "owner-1");
        version.setParsedMetadataJson("""
                {
                  "frontmatter": {
                    "keywords": ["workflow"]
                  }
                }
                """);

        LabelDefinition label = new LabelDefinition("code-generation", LabelType.RECOMMENDED, true, 1, "admin");
        setField(label, "id", 10L);

        when(skillRepository.findById(1L)).thenReturn(Optional.of(skill));
        when(namespaceRepository.findById(7L)).thenReturn(Optional.of(namespace));
        when(skillVersionRepository.findById(103L)).thenReturn(Optional.of(version));
        when(skillLabelRepository.findBySkillId(1L)).thenReturn(List.of(new SkillLabel(1L, 10L, "admin")));
        when(labelDefinitionRepository.findByIdIn(List.of(10L))).thenReturn(List.of(label));
        when(labelTranslationRepository.findByLabelIdIn(List.of(10L))).thenReturn(List.of(
                new LabelTranslation(10L, "en", "Code Generation"),
                new LabelTranslation(10L, "zh", "代码生成")
        ));

        PostgresSearchRebuildService service = new PostgresSearchRebuildService(
                skillRepository,
                namespaceRepository,
                skillVersionRepository,
                labelDefinitionRepository,
                labelTranslationRepository,
                skillLabelRepository,
                searchIndexService,
                new SearchTextTokenizer()
        );

        service.rebuildBySkill(1L);

        ArgumentCaptor<SkillSearchDocument> captor = ArgumentCaptor.forClass(SkillSearchDocument.class);
        verify(searchIndexService).index(captor.capture());
        SkillSearchDocument document = captor.getValue();
        assertThat(document.keywords()).contains("workflow");
        assertThat(document.keywords()).contains("Code Generation");
        assertThat(document.keywords()).contains("代码生成");
    }

    private PostgresSearchRebuildService newService(SkillRepository skillRepository,
                                                    NamespaceRepository namespaceRepository,
                                                    SkillVersionRepository skillVersionRepository,
                                                    SearchIndexService searchIndexService) {
        LabelDefinitionRepository labelDefinitionRepository = mock(LabelDefinitionRepository.class);
        LabelTranslationRepository labelTranslationRepository = mock(LabelTranslationRepository.class);
        SkillLabelRepository skillLabelRepository = mock(SkillLabelRepository.class);
        when(skillLabelRepository.findBySkillId(org.mockito.ArgumentMatchers.anyLong())).thenReturn(List.of());
        when(labelDefinitionRepository.findByIdIn(org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of());
        when(labelTranslationRepository.findByLabelIdIn(org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of());
        return new PostgresSearchRebuildService(
                skillRepository,
                namespaceRepository,
                skillVersionRepository,
                labelDefinitionRepository,
                labelTranslationRepository,
                skillLabelRepository,
                searchIndexService,
                new SearchTextTokenizer()
        );
    }

    private void setField(Object target, String fieldName, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
