package com.harsh.context_broker.contextBroker.dto.integration;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public class JiraConfigurationUpdateRequest {
    @NotBlank(message = "JQL filter is required")
    @Size(max = 2000, message = "JQL filter exceeds maximum length")
    private String jqlFilter;

    public String getJqlFilter() {
        return jqlFilter;
    }

    public void setJqlFilter(String jqlFilter) {
        this.jqlFilter = jqlFilter;
    }
}
