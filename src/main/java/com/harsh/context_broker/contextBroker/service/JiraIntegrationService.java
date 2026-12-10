package com.harsh.context_broker.contextBroker.service;

import com.harsh.context_broker.contextBroker.client.AtlassianOAuthClient;
import com.harsh.context_broker.contextBroker.config.jiraoauth.JiraOAuthProperties;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.JiraProjectSearchResponse;
import com.harsh.context_broker.contextBroker.entity.JiraIntegration;
import com.harsh.context_broker.contextBroker.exception.JiraJqlValidationException;
import com.harsh.context_broker.contextBroker.model.JiraConnectionStatus;
import com.harsh.context_broker.contextBroker.model.JiraIntegrationType;
import com.harsh.context_broker.contextBroker.model.JiraWebhookHealth;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.JiraWebhookRegistrationRequest;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.JiraWebhookRegistrationResponse;
import com.harsh.context_broker.contextBroker.repository.JiraIntegrationRepository;
import com.harsh.context_broker.contextBroker.security.credential.CredentialEncryptionService;
import com.harsh.context_broker.contextBroker.tenant.TenantContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class JiraIntegrationService {
    private static final int MAX_JQL_LENGTH = 2000;
    private static final List<String> DEFAULT_WEBHOOK_EVENTS = List.of(
            "jira:issue_created",
            "jira:issue_updated",
            "jira:issue_deleted"
    );

    private final JiraIntegrationRepository repository;
    private final CredentialEncryptionService encryptionService;
    private final AtlassianOAuthClient atlassianOAuthClient;
    private final JiraOAuthProperties jiraOAuthProperties;

    public JiraIntegrationService(JiraIntegrationRepository repository, CredentialEncryptionService encryptionService) {
        this(repository, encryptionService, null, null);
    }

    @Autowired
    public JiraIntegrationService(
            JiraIntegrationRepository repository,
            CredentialEncryptionService encryptionService,
            AtlassianOAuthClient atlassianOAuthClient,
            JiraOAuthProperties jiraOAuthProperties
    ) {
        this.repository = repository;
        this.encryptionService = encryptionService;
        this.atlassianOAuthClient = atlassianOAuthClient;
        this.jiraOAuthProperties = jiraOAuthProperties;
    }

    public JiraIntegration create(String jiraWebhookId, String webhookSecret) {
        String tenantId = TenantContext.requireTenantId();

        if (repository.findByJiraWebhookId(jiraWebhookId).isPresent()) {
            throw new IllegalArgumentException("Jira integration already exists");
        }

        JiraIntegration integration = new JiraIntegration();
        integration.setTenantId(tenantId);
        integration.setJiraWebhookId(jiraWebhookId);
        integration.setIntegrationType(JiraIntegrationType.MANUAL);
        integration.setWebhookSecret(encryptionService.encrypt(webhookSecret));
        integration.setConnectionStatus(JiraConnectionStatus.CONNECTED);
        integration.setWebhookHealth(JiraWebhookHealth.HEALTHY);

        return repository.save(integration);
    }

    public JiraIntegration createFromOAuth(
            String cloudId,
            String siteUrl,
            String siteName,
            String accessToken,
            String refreshToken
    ) {
        String tenantId = TenantContext.requireTenantId();

        if (cloudId == null || cloudId.isBlank()) {
            throw new IllegalArgumentException("Jira cloud ID is missing");
        }
        if (siteUrl == null || siteUrl.isBlank()) {
            throw new IllegalArgumentException("Jira site URL is missing");
        }
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalArgumentException("Jira access token is missing");
        }
        JiraIntegration existingByCloud = repository.findByTenantIdAndCloudId(tenantId, cloudId).orElse(null);

        JiraIntegration integration = existingByCloud != null ? existingByCloud : new JiraIntegration();
        integration.setTenantId(tenantId);
        integration.setIntegrationType(JiraIntegrationType.OAUTH);
        integration.setCloudId(cloudId);
        integration.setSiteUrl(siteUrl);
        integration.setSiteName(siteName);
        integration.setAccessTokenEncrypted(encryptionService.encrypt(accessToken));
        if (refreshToken != null && !refreshToken.isBlank()) {
            integration.setRefreshTokenEncrypted(encryptionService.encrypt(refreshToken));
        }

        if (integration.getJqlFilter() == null || integration.getJqlFilter().isBlank()) {
            integration.setConnectionStatus(JiraConnectionStatus.CONFIGURATION_REQUIRED);
            integration.setWebhookHealth(JiraWebhookHealth.DISABLED);
            integration.setJiraWebhookId(null);
        } else if (integration.getJiraWebhookId() == null || integration.getJiraWebhookId().isBlank()) {
            integration.setConnectionStatus(JiraConnectionStatus.WEBHOOK_SETUP_PENDING);
            integration.setWebhookHealth(JiraWebhookHealth.DEGRADED);
        } else {
            integration.setConnectionStatus(JiraConnectionStatus.CONNECTED);
            integration.setWebhookHealth(JiraWebhookHealth.HEALTHY);
        }

        return repository.save(integration);
    }

    public JiraIntegration configureJqlFilter(Long integrationId, String rawJqlFilter) {
        JiraIntegration integration = getByIdAndTenant(integrationId);
        ensureOAuthIntegration(integration);
        String normalizedJql = validateAndNormalizeJql(rawJqlFilter);
        String accessToken = requireAccessToken(integration);
        validateRemoteJql(integration.getCloudId(), accessToken, normalizedJql);

        integration.setJqlFilter(normalizedJql);
        integration.setConnectionStatus(JiraConnectionStatus.WEBHOOK_SETUP_PENDING);
        integration.setWebhookHealth(JiraWebhookHealth.DEGRADED);
        JiraIntegration saved = repository.save(integration);
        return registerOrUpdateWebhook(saved, accessToken);
    }

    public JiraIntegration retryWebhookRegistration(Long integrationId) {
        JiraIntegration integration = getByIdAndTenant(integrationId);
        ensureOAuthIntegration(integration);
        if (integration.getJqlFilter() == null || integration.getJqlFilter().isBlank()) {
            throw new IllegalStateException("Jira integration configuration is required before webhook setup");
        }
        String accessToken = requireAccessToken(integration);
        validateRemoteJql(integration.getCloudId(), accessToken, integration.getJqlFilter());
        integration.setConnectionStatus(JiraConnectionStatus.WEBHOOK_SETUP_PENDING);
        integration.setWebhookHealth(JiraWebhookHealth.DEGRADED);
        JiraIntegration saved = repository.save(integration);
        return registerOrUpdateWebhook(saved, accessToken);
    }

    public List<JiraProjectSearchResponse.JiraProjectSummary> getProjects(Long integrationId) {
        JiraIntegration integration = getByIdAndTenant(integrationId);
        ensureOAuthIntegration(integration);
        String accessToken = requireAccessToken(integration);
        return atlassianOAuthClient.getProjects(integration.getCloudId(), accessToken);
    }

    public List<JiraIntegration> getCurrentTenantIntegrations() {
        String tenantId = TenantContext.requireTenantId();
        return repository.findAllByTenantIdOrderByCreatedAtDesc(tenantId);
    }

    public JiraIntegration getByIdAndTenant(Long integrationId) {
        String tenantId = TenantContext.requireTenantId();
        return repository.findByIdAndTenantId(integrationId, tenantId)
                .orElseThrow(() -> new IllegalArgumentException("Jira integration not found for this tenant"));
    }

    public JiraIntegration disconnect(Long integrationId) {
        String tenantId = TenantContext.requireTenantId();
        JiraIntegration integration = repository.findByIdAndTenantId(integrationId, tenantId)
                .orElseThrow(() -> new IllegalArgumentException("Jira integration not found for this tenant"));

        boolean remoteCleanupFailed = false;
        if (atlassianOAuthClient != null && integration.getCloudId() != null && integration.getJiraWebhookId() != null) {
            String accessToken = null;
            if (integration.getAccessTokenEncrypted() != null && !integration.getAccessTokenEncrypted().isBlank()) {
                try {
                    accessToken = encryptionService.decrypt(integration.getAccessTokenEncrypted());
                } catch (Exception ignored) {
                    accessToken = null;
                }
            }
            if (accessToken != null && !accessToken.isBlank()) {
                try {
                    atlassianOAuthClient.deleteWebhook(integration.getCloudId(), integration.getJiraWebhookId(), accessToken);
                } catch (Exception e) {
                    remoteCleanupFailed = true;
                }
            }
        }

        integration.setConnectionStatus(JiraConnectionStatus.DISCONNECTED);
        integration.setWebhookHealth(remoteCleanupFailed ? JiraWebhookHealth.FAILED : JiraWebhookHealth.DISABLED);
        integration.setAccessTokenEncrypted(null);
        integration.setRefreshTokenEncrypted(null);
        integration.setWebhookSecret(null);
        integration.setJiraWebhookId(null);
        return repository.save(integration);
    }

    private JiraIntegration registerOrUpdateWebhook(JiraIntegration integration, String accessToken) {
        if (jiraOAuthProperties == null || jiraOAuthProperties.getWebhookUrl() == null || jiraOAuthProperties.getWebhookUrl().isBlank()) {
            throw markWebhookSetupFailed(integration, "Jira webhook URL is not configured on the server");
        }
        if (atlassianOAuthClient == null) {
            throw markWebhookSetupFailed(integration, "Jira webhook client is unavailable");
        }

        String previousWebhookId = integration.getJiraWebhookId();
        if (previousWebhookId != null && !previousWebhookId.isBlank()) {
            try {
                atlassianOAuthClient.deleteWebhook(integration.getCloudId(), previousWebhookId, accessToken);
            } catch (Exception e) {
                throw markWebhookSetupFailed(integration, "Unable to update existing Jira webhook registration");
            }
        }

        JiraWebhookRegistrationRequest request = new JiraWebhookRegistrationRequest(
                jiraOAuthProperties.getWebhookUrl(),
                List.of(new JiraWebhookRegistrationRequest.WebhookDetails(integration.getJqlFilter(), DEFAULT_WEBHOOK_EVENTS))
        );

        JiraWebhookRegistrationResponse response;
        try {
            response = atlassianOAuthClient.registerWebhooks(integration.getCloudId(), accessToken, request);
        } catch (Exception e) {
            throw markWebhookSetupFailed(integration, "Jira webhook registration failed");
        }

        String createdWebhookId = extractCreatedWebhookId(response);
        if (createdWebhookId == null) {
            throw markWebhookSetupFailed(integration, "Jira webhook registration failed");
        }

        integration.setJiraWebhookId(createdWebhookId);
        integration.setConnectionStatus(JiraConnectionStatus.CONNECTED);
        integration.setWebhookHealth(JiraWebhookHealth.HEALTHY);
        try {
            return repository.save(integration);
        } catch (RuntimeException persistenceFailure) {
            try {
                atlassianOAuthClient.deleteWebhook(integration.getCloudId(), createdWebhookId, accessToken);
            } catch (Exception ignored) {
                // Best effort compensation to avoid orphaned remote webhooks.
            }
            throw persistenceFailure;
        }
    }

    private String requireAccessToken(JiraIntegration integration) {
        if (integration.getAccessTokenEncrypted() == null || integration.getAccessTokenEncrypted().isBlank()) {
            integration.setConnectionStatus(JiraConnectionStatus.REAUTH_REQUIRED);
            integration.setWebhookHealth(JiraWebhookHealth.FAILED);
            repository.save(integration);
            throw new IllegalStateException("Jira re-authorization is required");
        }
        try {
            return encryptionService.decrypt(integration.getAccessTokenEncrypted());
        } catch (Exception ex) {
            integration.setConnectionStatus(JiraConnectionStatus.REAUTH_REQUIRED);
            integration.setWebhookHealth(JiraWebhookHealth.FAILED);
            repository.save(integration);
            throw new IllegalStateException("Jira re-authorization is required");
        }
    }

    private void validateRemoteJql(String cloudId, String accessToken, String normalizedJql) {
        try {
            atlassianOAuthClient.validateJql(cloudId, accessToken, normalizedJql);
        } catch (JiraJqlValidationException e) {
            throw e;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Unable to validate Jira JQL filter");
        }
    }

    private String validateAndNormalizeJql(String rawJqlFilter) {
        if (rawJqlFilter == null || rawJqlFilter.isBlank()) {
            throw new JiraJqlValidationException("JQL filter is required");
        }
        String normalized = rawJqlFilter.trim();
        if (normalized.length() > MAX_JQL_LENGTH) {
            throw new JiraJqlValidationException("JQL filter exceeds maximum length of " + MAX_JQL_LENGTH + " characters");
        }
        if (containsControlCharacters(normalized)) {
            throw new JiraJqlValidationException("JQL filter contains unsupported control characters");
        }
        return normalized;
    }

    private boolean containsControlCharacters(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t') {
                return true;
            }
        }
        return false;
    }

    private void ensureOAuthIntegration(JiraIntegration integration) {
        if (integration.getIntegrationType() != JiraIntegrationType.OAUTH) {
            throw new IllegalArgumentException("Jira OAuth integration is required");
        }
        if (integration.getCloudId() == null || integration.getCloudId().isBlank()) {
            throw new IllegalStateException("Jira cloud ID is missing for this integration");
        }
    }

    private IllegalStateException markWebhookSetupFailed(JiraIntegration integration, String message) {
        integration.setConnectionStatus(JiraConnectionStatus.WEBHOOK_SETUP_FAILED);
        integration.setWebhookHealth(JiraWebhookHealth.FAILED);
        repository.save(integration);
        return new IllegalStateException(message);
    }

    private String extractCreatedWebhookId(JiraWebhookRegistrationResponse webhookResponse) {
        if (webhookResponse == null || webhookResponse.webhookRegistrationResult() == null
                || webhookResponse.webhookRegistrationResult().isEmpty()) {
            return null;
        }
        for (JiraWebhookRegistrationResponse.WebhookResult result : webhookResponse.webhookRegistrationResult()) {
            if (result.createdWebhookId() != null) {
                return result.createdWebhookId().toString();
            }
        }
        return null;
    }
}
