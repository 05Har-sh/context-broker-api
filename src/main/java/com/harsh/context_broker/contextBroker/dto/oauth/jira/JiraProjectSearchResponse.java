package com.harsh.context_broker.contextBroker.dto.oauth.jira;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record JiraProjectSearchResponse(
        List<JiraProjectSummary> values
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record JiraProjectSummary(
            String id,
            String key,
            String name
    ) {
    }
}
