package com.harsh.context_broker.contextBroker.service;

import com.harsh.context_broker.contextBroker.client.AtlassianOAuthClient;
import com.harsh.context_broker.contextBroker.config.jiraoauth.JiraOAuthProperties;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.JiraWebhookRegistrationResponse;
import com.harsh.context_broker.contextBroker.entity.JiraIntegration;
import com.harsh.context_broker.contextBroker.exception.JiraJqlValidationException;
import com.harsh.context_broker.contextBroker.model.JiraConnectionStatus;
import com.harsh.context_broker.contextBroker.model.JiraIntegrationType;
import com.harsh.context_broker.contextBroker.model.JiraWebhookHealth;
import com.harsh.context_broker.contextBroker.repository.JiraIntegrationRepository;
import com.harsh.context_broker.contextBroker.security.credential.CredentialEncryptionService;
import com.harsh.context_broker.contextBroker.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JiraIntegrationServiceTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void shouldCreateManualJiraIntegration() {
        JiraIntegrationRepository repository = mock(JiraIntegrationRepository.class);
        CredentialEncryptionService encryptionService = mock(CredentialEncryptionService.class);
        JiraIntegrationService service = new JiraIntegrationService(repository, encryptionService);

        TenantContext.setTenantId("tenant-123");
        when(repository.findByJiraWebhookId("webhook-1")).thenReturn(Optional.empty());
        when(encryptionService.encrypt("secret-abc")).thenReturn("encrypted-secret");
        when(repository.save(any(JiraIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        JiraIntegration integration = service.create("webhook-1", "secret-abc");

        assertThat(integration.getTenantId()).isEqualTo("tenant-123");
        assertThat(integration.getJiraWebhookId()).isEqualTo("webhook-1");
        assertThat(integration.getWebhookSecret()).isEqualTo("encrypted-secret");
        assertThat(integration.getIntegrationType()).isEqualTo(JiraIntegrationType.MANUAL);
        verify(encryptionService).encrypt("secret-abc");
    }

    @Test
    void shouldCreateOAuthIntegrationAsConfigurationRequiredWhenJqlMissing() {
        JiraIntegrationRepository repository = mock(JiraIntegrationRepository.class);
        CredentialEncryptionService encryptionService = mock(CredentialEncryptionService.class);
        JiraIntegrationService service = new JiraIntegrationService(repository, encryptionService);

        TenantContext.setTenantId("tenant-123");
        when(repository.findByTenantIdAndCloudId("tenant-123", "cloud-123")).thenReturn(Optional.empty());
        when(encryptionService.encrypt("access-token")).thenReturn("enc-access");
        when(encryptionService.encrypt("refresh-token")).thenReturn("enc-refresh");
        when(repository.save(any(JiraIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));

        JiraIntegration integration = service.createFromOAuth(
                "cloud-123",
                "https://mycompany.atlassian.net",
                "My Jira",
                "access-token",
                "refresh-token"
        );

        assertThat(integration.getConnectionStatus()).isEqualTo(JiraConnectionStatus.CONFIGURATION_REQUIRED);
        assertThat(integration.getWebhookHealth()).isEqualTo(JiraWebhookHealth.DISABLED);
        assertThat(integration.getJiraWebhookId()).isNull();
    }

    @Test
    void shouldConfigureJqlAndRegisterWebhookForTenantOwnedIntegration() {
        JiraIntegrationRepository repository = mock(JiraIntegrationRepository.class);
        CredentialEncryptionService encryptionService = mock(CredentialEncryptionService.class);
        AtlassianOAuthClient oauthClient = mock(AtlassianOAuthClient.class);
        JiraOAuthProperties properties = new JiraOAuthProperties();
        properties.setWebhookUrl("https://api.example.com/incoming/jira");
        JiraIntegrationService service = new JiraIntegrationService(repository, encryptionService, oauthClient, properties);

        TenantContext.setTenantId("tenant-123");
        JiraIntegration integration = new JiraIntegration();
        integration.setId(99L);
        integration.setTenantId("tenant-123");
        integration.setIntegrationType(JiraIntegrationType.OAUTH);
        integration.setCloudId("cloud-123");
        integration.setAccessTokenEncrypted("enc-token");

        when(repository.findByIdAndTenantId(99L, "tenant-123")).thenReturn(Optional.of(integration));
        when(encryptionService.decrypt("enc-token")).thenReturn("access-token");
        when(repository.save(any(JiraIntegration.class))).thenAnswer(invocation -> invocation.getArgument(0));
        when(oauthClient.registerWebhooks(eq("cloud-123"), eq("access-token"), any()))
                .thenReturn(new JiraWebhookRegistrationResponse(
                        java.util.List.of(new JiraWebhookRegistrationResponse.WebhookResult(555L, java.util.List.of()))
                ));

        JiraIntegration updated = service.configureJqlFilter(99L, "project = CAUS");

        assertThat(updated.getJqlFilter()).isEqualTo("project = CAUS");
        assertThat(updated.getJiraWebhookId()).isEqualTo("555");
        assertThat(updated.getConnectionStatus()).isEqualTo(JiraConnectionStatus.CONNECTED);
        assertThat(updated.getWebhookHealth()).isEqualTo(JiraWebhookHealth.HEALTHY);
        verify(oauthClient).validateJql("cloud-123", "access-token", "project = CAUS");
    }

    @Test
    void shouldRejectConfigurationForAnotherTenant() {
        JiraIntegrationRepository repository = mock(JiraIntegrationRepository.class);
        CredentialEncryptionService encryptionService = mock(CredentialEncryptionService.class);
        AtlassianOAuthClient oauthClient = mock(AtlassianOAuthClient.class);
        JiraOAuthProperties properties = new JiraOAuthProperties();
        properties.setWebhookUrl("https://api.example.com/incoming/jira");
        JiraIntegrationService service = new JiraIntegrationService(repository, encryptionService, oauthClient, properties);

        TenantContext.setTenantId("tenant-A");
        when(repository.findByIdAndTenantId(50L, "tenant-A")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.configureJqlFilter(50L, "project = A"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not found");
    }

    @Test
    void shouldRejectBlankJqlFilter() {
        JiraIntegrationRepository repository = mock(JiraIntegrationRepository.class);
        CredentialEncryptionService encryptionService = mock(CredentialEncryptionService.class);
        AtlassianOAuthClient oauthClient = mock(AtlassianOAuthClient.class);
        JiraOAuthProperties properties = new JiraOAuthProperties();
        properties.setWebhookUrl("https://api.example.com/incoming/jira");
        JiraIntegrationService service = new JiraIntegrationService(repository, encryptionService, oauthClient, properties);

        TenantContext.setTenantId("tenant-123");
        JiraIntegration integration = new JiraIntegration();
        integration.setId(99L);
        integration.setTenantId("tenant-123");
        integration.setIntegrationType(JiraIntegrationType.OAUTH);
        integration.setCloudId("cloud-123");
        integration.setAccessTokenEncrypted("enc-token");
        when(repository.findByIdAndTenantId(99L, "tenant-123")).thenReturn(Optional.of(integration));

        assertThatThrownBy(() -> service.configureJqlFilter(99L, "   "))
                .isInstanceOf(JiraJqlValidationException.class)
                .hasMessageContaining("required");

        verify(oauthClient, never()).validateJql(any(), any(), any());
    }
}
