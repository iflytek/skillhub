package com.iflytek.skillhub.search;

import java.util.List;

/** Retrieves only currently installable, version-pinned marketplace entries. */
public interface SkillDiscoveryQueryService {
    int DEFAULT_TOP_K = 100;
    int MIN_TOP_K = 10;
    int MAX_TOP_K = 500;

    record Hit(String namespace, String slug, String version, String displayName, String summary,
               String source, String matchType, String evidence) {}

    record Page(List<Hit> hits, String nextCursor) {}

    Page discover(SearchQuery query, int topK, String cursor);
}
