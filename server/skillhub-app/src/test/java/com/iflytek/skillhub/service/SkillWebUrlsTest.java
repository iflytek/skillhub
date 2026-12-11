package com.iflytek.skillhub.service;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class SkillWebUrlsTest {
    @Test
    void buildsEncodedSegmentsWithConfiguredDeploymentPrefix() {
        var urls = new SkillWebUrls(" https://skills.example/team/ ");
        assertThat(urls.detail("团队 /", "a+b#?%"))
                .isEqualTo("https://skills.example/team/space/%E5%9B%A2%E9%98%9F%20%2F/a%2Bb%23%3F%25");
    }

    @Test
    void usesServletContextWhenThePublicUrlHasNoDeploymentPrefix() {
        assertThat(new SkillWebUrls("https://skills.example/").basePathOr("/portal")).isEqualTo("/portal");
        assertThat(new SkillWebUrls("").basePathOr("/portal")).isEqualTo("/portal");
        assertThat(new SkillWebUrls("https://skills.example/team/").basePathOr("/portal")).isEqualTo("/team");
    }

    @Test
    void absentOrUnsafeConfigurationNeverInventsAPublicAddress() {
        for (String base : new String[] {null, "", "  ", "//evil.example", "javascript:alert(1)",
                "https://user:password@example.com", "https://example.com?q=1", "https://example.com#x",
                "https://example.com\\evil", "https://example.com:99999", "https://example.com/\npath"}) {
            assertThat(new SkillWebUrls(base).detail("team", "demo")).isNull();
        }
    }

    @Test
    void comparesBrowserOriginAgainstTheConfiguredPublicDeployment() {
        var urls = new SkillWebUrls("https://skills.example.com/skillhub");
        assertThat(urls.matchesOrigin("https://skills.example.com")).isTrue();
        assertThat(urls.matchesOrigin("https://skills.example.com:443")).isTrue();
        assertThat(urls.matchesOrigin(" https://skills.example.com ")).isTrue();
        assertThat(urls.matchesOrigin("https://skills.example.com:8443")).isFalse();
        assertThat(urls.matchesOrigin("http://skills.example.com")).isFalse();
        assertThat(urls.matchesOrigin("https://other.example.com")).isFalse();
        assertThat(urls.matchesOrigin("https://skills.example.com/evil")).isFalse();
        assertThat(urls.matchesOrigin("https://user:pass@skills.example.com")).isFalse();
        assertThat(urls.matchesOrigin("null")).isFalse();
        assertThat(urls.matchesOrigin(null)).isFalse();
        assertThat(new SkillWebUrls("http://internal.example:8080").matchesOrigin("http://internal.example:8080")).isTrue();
        assertThat(new SkillWebUrls("").matchesOrigin("https://skills.example.com")).isFalse();
    }
}
