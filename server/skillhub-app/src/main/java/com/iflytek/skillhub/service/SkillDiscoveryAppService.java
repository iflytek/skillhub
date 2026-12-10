package com.iflytek.skillhub.service;

import com.iflytek.skillhub.domain.namespace.NamespaceRole;
import com.iflytek.skillhub.dto.SkillDiscoveryRequest;
import com.iflytek.skillhub.dto.SkillDiscoveryResponse;
import com.iflytek.skillhub.search.SkillDiscoveryQueryService;
import com.iflytek.skillhub.search.SkillSearchSource;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

@Service
public class SkillDiscoveryAppService {
    private final SkillSearchAppService search;
    private final SkillDiscoveryQueryService discovery;
    private final MessageSource messages;

    public SkillDiscoveryAppService(SkillSearchAppService search, SkillDiscoveryQueryService discovery, MessageSource messages) {
        this.search = search;
        this.discovery = discovery;
        this.messages = messages;
    }

    public SkillDiscoveryResponse discover(SkillDiscoveryRequest request, String userId, Map<Long, NamespaceRole> roles,
                                          Locale requestLocale) {
        var source = SkillSearchSource.valueOf(request.source().toUpperCase(Locale.ROOT));
        var query = search.discoveryQuery(request.task(), request.namespace(), request.limit(), userId, roles, source);
        var page = discovery.discover(query, request.topK(), request.cursor());
        Locale locale = request.locale() == null ? requestLocale : Locale.forLanguageTag(request.locale());
        var items = new ArrayList<SkillDiscoveryResponse.Item>(page.hits().size());
        for (var hit : page.hits()) {
            String reason = hit.evidence() == null
                    ? messages.getMessage("discovery.reason." + hit.matchType(), null, locale)
                    : messages.getMessage("discovery.reason.evidence", new Object[]{hit.evidence()}, locale);
            items.add(new SkillDiscoveryResponse.Item(hit.namespace(), hit.slug(), hit.version(), hit.displayName(),
                    hit.summary(), hit.source(), items.size() + 1, hit.matchType(), reason));
        }
        return new SkillDiscoveryResponse(items, page.nextCursor());
    }
}
