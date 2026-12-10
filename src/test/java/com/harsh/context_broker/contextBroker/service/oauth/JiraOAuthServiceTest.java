package com.harsh.context_broker.contextBroker.service.oauth;

import com.harsh.context_broker.contextBroker.client.AtlassianOAuthClient;
import com.harsh.context_broker.contextBroker.config.jiraoauth.JiraOAuthProperties;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.AtlassianAccessibleResourceResponse;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.AtlassianOAuthTokenResponse;
import com.harsh.context_broker.contextBroker.entity.JiraIntegration;
import com.harsh.context_broker.contextBroker.model.JiraConnectionStatus;
import com.harsh.context_broker.contextBroker.oauth.OAuthStateData;
import com.harsh.context_broker.contextBroker.oauth.jirastate.JiraOAuthStateService;
import com.harsh.context_broker.contextBroker.service.JiraIntegrationService;
import com.harsh.context_broker.contextBroker.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class JiraOAuthServiceTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void shouldCreateAuthorizationUrlUsingTenantContextAndState() {
        JiraOAuthProperties properties = new JiraOAuthProperties();
        properties.setClientId("jira-client-id");
        properties.setScopes("read:jira-work write:jira-work");
        properties.setRedirectUri("https://example.com/jira/callback");

        JiraOAuthStateService stateService = mock(JiraOAuthStateService.class);
        when(stateService.createState("tenant-123", "user-456")).thenReturn("state-abc");

        JiraOAuthService service = new JiraOAuthService(properties, stateService, mock(AtlassianOAuthClient.class), mock(JiraIntegrationService.class));
        TenantContext.setTenantId("tenant-123");

        String authorizationUrl = service.createAuthorizationUrl(new UsernamePasswordAuthenticationToken("user-456", null));

        assertThat(authorizationUrl)
                .startsWith("https://auth.atlassian.com/authorize")
                .contains("audience=api.atlassian.com")
                .contains("client_id=jira-client-id")
                .contains("scope=read:jira-work%20write:jira-work")
                .contains("redirect_uri=https://example.com/jira/callback")
                .contains("state=state-abc")
                .contains("response_type=code")
                .contains("prompt=consent");

        verify(stateService).createState("tenant-123", "user-456");
    }

    @Test
    void shouldRejectMissingJiraAuthorizationCode() {
        JiraOAuthService service = new JiraOAuthService(new JiraOAuthProperties(), mock(JiraOAuthStateService.class), mock(AtlassianOAuthClient.class), mock(JiraIntegrationService.class));

        assertThatThrownBy(() -> service.exchangeCode(null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing");
    }

    @Test
    void shouldSelectSingleAccessibleResource() {
        JiraOAuthService service = new JiraOAuthService(new JiraOAuthProperties(), mock(JiraOAuthStateService.class), mock(AtlassianOAuthClient.class), mock(JiraIntegrationService.class));
        AtlassianAccessibleResourceResponse resource = new AtlassianAccessibleResourceResponse(
                "cloud-123", "My Jira", "https://mycompany.atlassian.net", List.of("read:jira-work"), null
        );

        assertThat(service.selectResource(List.of(resource))).isEqualTo(resource);
    }

    @Test
    void shouldHandleSuccessfulCallbackWithoutJqlAndNotRegisterWebhook() {
        JiraOAuthProperties properties = new JiraOAuthProperties();
        JiraOAuthStateService stateService = mock(JiraOAuthStateService.class);
        AtlassianOAuthClient oauthClient = mock(AtlassianOAuthClient.class);
        JiraIntegrationService integrationService = mock(JiraIntegrationService.class);
        JiraOAuthService service = new JiraOAuthService(properties, stateService, oauthClient, integrationService);

        when(stateService.consumeState("state-abc")).thenReturn(new OAuthStateData("tenant-123", "user-456"));
        when(oauthClient.exchangeCode("code-123")).thenReturn(new AtlassianOAuthTokenResponse("access-token", 3600L, "read:jira-work", "refresh-token"));
        when(oauthClient.getAccessibleResources("access-token")).thenReturn(List.of(
                new AtlassianAccessibleResourceResponse("cloud-123", "My Jira", "https://mycompany.atlassian.net", List.of("read:jira-work"), null)
        ));

        JiraIntegration created = new JiraIntegration();
        created.setId(22L);
        created.setConnectionStatus(JiraConnectionStatus.CONFIGURATION_REQUIRED);
        when(integrationService.createFromOAuth("cloud-123", "https://mycompany.atlassian.net", "My Jira", "access-token", "refresh-token"))
                .thenReturn(created);

        JiraIntegration result = service.handleCallback("code-123", "state-abc");

        assertThat(result.getConnectionStatus()).isEqualTo(JiraConnectionStatus.CONFIGURATION_REQUIRED);
        verify(integrationService, never()).retryWebhookRegistration(22L);
        assertThat(TenantContext.getTenantId()).isNull();
    }

    @Test
    void shouldRetryWebhookRegistrationWhenSavedJqlExists() {
        JiraOAuthProperties properties = new JiraOAuthProperties();
        JiraOAuthStateService stateService = mock(JiraOAuthStateService.class);
        AtlassianOAuthClient oauthClient = mock(AtlassianOAuthClient.class);
        JiraIntegrationService integrationService = mock(JiraIntegrationService.class);
        JiraOAuthService service = new JiraOAuthService(properties, stateService, oauthClient, integrationService);

        when(stateService.consumeState("state-abc")).thenReturn(new OAuthStateData("tenant-123", "user-456"));
        when(oauthClient.exchangeCode("code-123")).thenReturn(new AtlassianOAuthTokenResponse("access-token", 3600L, "read:jira-work", "refresh-token"));
        when(oauthClient.getAccessibleResources("access-token")).thenReturn(List.of(
                new AtlassianAccessibleResourceResponse("cloud-123", "My Jira", "https://mycompany.atlassian.net", List.of("read:jira-work"), null)
        ));

        JiraIntegration created = new JiraIntegration();
        created.setId(22L);
        created.setJqlFilter("project = CAUS");
        created.setConnectionStatus(JiraConnectionStatus.WEBHOOK_SETUP_PENDING);
        when(integrationService.createFromOAuth("cloud-123", "https://mycompany.atlassian.net", "My Jira", "access-token", "refresh-token"))
                .thenReturn(created);

        service.handleCallback("code-123", "state-abc");

        verify(integrationService).retryWebhookRegistration(22L);
    }

    @Test
    void shouldNotFailOAuthWhenWebhookRetryFails() {
        JiraOAuthProperties properties = new JiraOAuthProperties();
        JiraOAuthStateService stateService = mock(JiraOAuthStateService.class);
        AtlassianOAuthClient oauthClient = mock(AtlassianOAuthClient.class);
        JiraIntegrationService integrationService = mock(JiraIntegrationService.class);
        JiraOAuthService service = new JiraOAuthService(properties, stateService, oauthClient, integrationService);

        when(stateService.consumeState("state-abc")).thenReturn(new OAuthStateData("tenant-123", "user-456"));
        when(oauthClient.exchangeCode("code-123")).thenReturn(new AtlassianOAuthTokenResponse("access-token", 3600L, "read:jira-work", "refresh-token"));
        when(oauthClient.getAccessibleResources("access-token")).thenReturn(List.of(
                new AtlassianAccessibleResourceResponse("cloud-123", "My Jira", "https://mycompany.atlassian.net", List.of("read:jira-work"), null)
        ));

        JiraIntegration created = new JiraIntegration();
        created.setId(22L);
        created.setJqlFilter("project = CAUS");
        when(integrationService.createFromOAuth("cloud-123", "https://mycompany.atlassian.net", "My Jira", "access-token", "refresh-token"))
                .thenReturn(created);
        doThrow(new IllegalStateException("registration failed")).when(integrationService).retryWebhookRegistration(22L);

        JiraIntegration result = service.handleCallback("code-123", "state-abc");

        assertThat(result).isNotNull();
    }

    @Test
    void shouldRejectMissingStateInCallback() {
        JiraOAuthService service = new JiraOAuthService(new JiraOAuthProperties(), mock(JiraOAuthStateService.class), mock(AtlassianOAuthClient.class), mock(JiraIntegrationService.class));

        assertThatThrownBy(() -> service.handleCallback("code-123", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("OAuth state");
    }

    @Test
    void shouldRejectMissingAccessTokenForAccessibleResources() {
        AtlassianOAuthClient oauthClient = mock(AtlassianOAuthClient.class);
        JiraOAuthService service = new JiraOAuthService(new JiraOAuthProperties(), mock(JiraOAuthStateService.class), oauthClient, mock(JiraIntegrationService.class));

        assertThatThrownBy(() -> service.getAccessibleResources(null))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(oauthClient);
    }
}
