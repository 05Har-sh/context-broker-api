package com.harsh.context_broker.contextBroker.controller.integration;

import com.harsh.context_broker.contextBroker.dto.integration.JiraConfigurationUpdateRequest;
import com.harsh.context_broker.contextBroker.dto.integration.JiraIntegrationRequest;
import com.harsh.context_broker.contextBroker.exception.JiraJqlValidationException;
import com.harsh.context_broker.contextBroker.entity.JiraIntegration;
import com.harsh.context_broker.contextBroker.service.JiraIntegrationService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/integrations/jira")
public class JiraIntegrationController {
    private final JiraIntegrationService integrationService;

    public JiraIntegrationController(JiraIntegrationService integrationService) {
        this.integrationService = integrationService;
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Void> create(@RequestBody JiraIntegrationRequest request) {
        integrationService.create(request.getJiraWebhookId(), request.getWebhookSecret());
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> status() {
        List<JiraIntegration> integrations = integrationService.getCurrentTenantIntegrations();
        List<Map<String, Object>> payload = integrations.stream()
                .map(integration -> {
                    Map<String, Object> row = new java.util.LinkedHashMap<>();
                    row.put("id", integration.getId());
                    row.put("siteName", integration.getSiteName() != null ? integration.getSiteName() : integration.getCloudId());
                    row.put("siteUrl", integration.getSiteUrl());
                    row.put("status", integration.getConnectionStatus() != null ? integration.getConnectionStatus().name() : "DISCONNECTED");
                    row.put("webhookHealth", integration.getWebhookHealth() != null ? integration.getWebhookHealth().name() : "HEALTHY");
                    row.put("cloudId", integration.getCloudId());
                    row.put("jqlConfigured", integration.getJqlFilter() != null && !integration.getJqlFilter().isBlank());
                    row.put("webhookIdConfigured", integration.getJiraWebhookId() != null && !integration.getJiraWebhookId().isBlank());
                    row.put("createdAt", integration.getCreatedAt());
                    row.put("updatedAt", integration.getUpdatedAt());
                    return row;
                })
                .toList();

        return ResponseEntity.ok(Map.of(
                "connected", !payload.isEmpty(),
                "count", payload.size(),
                "integrations", payload
        ));
    }

    @DeleteMapping("/{integrationId}")
    public ResponseEntity<Map<String, Object>> disconnect(@PathVariable Long integrationId) {
        JiraIntegration integration = integrationService.disconnect(integrationId);
        return ResponseEntity.ok(Map.of(
                "disconnected", true,
                "integrationId", integration.getId(),
                "status", integration.getConnectionStatus().name()
        ));
    }

    @GetMapping("/{integrationId}/configuration")
    public ResponseEntity<Map<String, Object>> getConfiguration(@PathVariable Long integrationId) {
        JiraIntegration integration = integrationService.getByIdAndTenant(integrationId);
        return ResponseEntity.ok(configurationPayload(integration));
    }

    @PutMapping("/{integrationId}/configuration")
    public ResponseEntity<Map<String, Object>> updateConfiguration(
            @PathVariable Long integrationId,
            @Valid @RequestBody JiraConfigurationUpdateRequest request
    ) {
        try {
            JiraIntegration integration = integrationService.configureJqlFilter(integrationId, request.getJqlFilter());
            return ResponseEntity.ok(configurationPayload(integration));
        } catch (JiraJqlValidationException e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "message", e.getMessage()
            ));
        } catch (IllegalStateException e) {
            JiraIntegration integration = integrationService.getByIdAndTenant(integrationId);
            Map<String, Object> response = new java.util.LinkedHashMap<>(configurationPayload(integration));
            response.put("message", e.getMessage());
            return ResponseEntity.status(HttpStatus.CONFLICT).body(response);
        }
    }

    @GetMapping("/{integrationId}/projects")
    public ResponseEntity<Map<String, Object>> getProjects(@PathVariable Long integrationId) {
        var projects = integrationService.getProjects(integrationId)
                .stream()
                .map(project -> Map.of(
                        "id", project.id(),
                        "key", project.key(),
                        "name", project.name()
                ))
                .toList();
        return ResponseEntity.ok(Map.of("projects", projects));
    }

    private Map<String, Object> configurationPayload(JiraIntegration integration) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("integrationId", integration.getId());
        payload.put("siteName", integration.getSiteName());
        payload.put("siteUrl", integration.getSiteUrl());
        payload.put("jqlFilter", integration.getJqlFilter());
        payload.put("status", integration.getConnectionStatus() != null ? integration.getConnectionStatus().name() : null);
        payload.put("webhookHealth", integration.getWebhookHealth() != null ? integration.getWebhookHealth().name() : null);
        payload.put("webhookIdConfigured", integration.getJiraWebhookId() != null && !integration.getJiraWebhookId().isBlank());
        payload.put("createdAt", integration.getCreatedAt());
        payload.put("updatedAt", integration.getUpdatedAt());
        return payload;
    }
}
