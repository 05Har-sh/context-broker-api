package com.harsh.context_broker.contextBroker.service.oauth;

import com.harsh.context_broker.contextBroker.client.AtlassianOAuthClient;
import com.harsh.context_broker.contextBroker.config.jiraoauth.JiraOAuthProperties;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.AtlassianAccessibleResourceResponse;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.AtlassianOAuthTokenResponse;
import com.harsh.context_broker.contextBroker.entity.JiraIntegration;
import com.harsh.context_broker.contextBroker.oauth.OAuthStateData;
import com.harsh.context_broker.contextBroker.oauth.jirastate.JiraOAuthStateService;
import com.harsh.context_broker.contextBroker.service.JiraIntegrationService;
import com.harsh.context_broker.contextBroker.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.List;

@Service
public class JiraOAuthService {
    private static final Logger log = LoggerFactory.getLogger(JiraOAuthService.class);
    private final JiraOAuthProperties properties;
    private final JiraOAuthStateService stateService;
    private final AtlassianOAuthClient oauthClient;
    private final JiraIntegrationService jiraIntegrationService;


    public JiraOAuthService(JiraOAuthProperties properties, JiraOAuthStateService stateService, AtlassianOAuthClient oauthClient, JiraIntegrationService jiraIntegrationService) {
        this.properties = properties;
        this.stateService = stateService;
        this.oauthClient = oauthClient;
        this.jiraIntegrationService = jiraIntegrationService;
    }
    public String createAuthorizationUrl(Authentication authentication) {
        String tenantId = TenantContext.requireTenantId();
        String userId = authentication != null ? authentication.getName() : "unknown";
        log.info("Creating Jira OAuth authorization URL: tenantId={}, userId={}, redirectUri={}, clientIdConfigured={}",
                tenantId,
                userId,
                properties.getRedirectUri(),
                properties.getClientId() != null && !properties.getClientId().isBlank());
        String state = stateService.createState(tenantId, userId);

        String authorizationUrl = UriComponentsBuilder.fromUriString("https://auth.atlassian.com/authorize")
                .queryParam("audience", "api.atlassian.com")
                .queryParam("client_id", properties.getClientId())
                .queryParam("scope", properties.getScopes())
                .queryParam("redirect_uri", properties.getRedirectUri())
                .queryParam("state", state)
                .queryParam("response_type", "code")
                .queryParam("prompt", "consent")
                .build()
                .encode()
                .toUriString();

        log.debug("Generated Jira OAuth state for tenantId={}, state={}", tenantId, state);
        return authorizationUrl;
    }
    public AtlassianOAuthTokenResponse exchangeCode(String code) {
        if (code == null || code.isBlank()) {
            throw new IllegalStateException("Jira authorization code is missing");
        }
        log.info("Exchanging Jira authorization code with Atlassian: codeLength={}, redirectUri={}, clientIdConfigured={}",
                code.length(),
                properties.getRedirectUri(),
                properties.getClientId() != null && !properties.getClientId().isBlank());
        AtlassianOAuthTokenResponse response = oauthClient.exchangeCode(code);
        if (response == null || response.accessToken() == null || response.accessToken().isBlank()) {
            log.error("Jira OAuth token exchange failed: responseWasNull={}, accessTokenPresent={}", response == null, response != null && response.accessToken() != null && !response.accessToken().isBlank());
            throw new IllegalStateException("Atlassian OAuth response does not contain an access token");
        }
        log.info("Jira OAuth token exchange succeeded: expiresIn={}, scopesPresent={}, refreshTokenPresent={}",
                response.expiresIn(),
                response.scope() != null && !response.scope().isBlank(),
                response.refreshToken() != null && !response.refreshToken().isBlank());
        return response;
    }

    public List<AtlassianAccessibleResourceResponse> getAccessibleResources(String accessToken) {
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalArgumentException(
                    "Jira access token is missing"
            );
        }
        log.info("Fetching accessible Jira resources for access token length={}", accessToken.length());
        List<AtlassianAccessibleResourceResponse> resources = oauthClient.getAccessibleResources(accessToken);
        log.info("Accessible Jira resources response received: count={}", resources == null ? 0 : resources.size());
        return resources;
    }
    public AtlassianAccessibleResourceResponse selectResource(List<AtlassianAccessibleResourceResponse> resources) {
        if (resources == null || resources.isEmpty()) {
            throw new IllegalStateException(
                    "No accessible Jira sites found"
            );
        }

        if (resources.size() > 1) {
            throw new IllegalStateException(
                    "Multiple Jira sites are accessible; site selection is required"
            );
        }

        return resources.get(0);
    }
    public JiraIntegration handleCallback(String code, String state) {

        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException(
                    "Jira authorization code is missing"
            );
        }

        if (state == null || state.isBlank()) {
            throw new IllegalArgumentException(
                    "Jira OAuth state is missing"
            );
        }

        log.info("Handling Jira OAuth callback: codeLength={}, stateLength={}", code.length(), state.length());

        OAuthStateData stateData =
                stateService.consumeState(state);
        log.info("Consumed Jira OAuth state: tenantId={}, userId={}", stateData.tenantId(), stateData.userId());

        TenantContext.setTenantId(stateData.tenantId());

        try {
            AtlassianOAuthTokenResponse token =
                    exchangeCode(code);

            List<AtlassianAccessibleResourceResponse> resources =
                    getAccessibleResources(token.accessToken());

            if (resources == null || resources.isEmpty()) {
                log.error("Jira OAuth callback failed: Atlassian returned no accessible Jira resources for tenantId={}", stateData.tenantId());
                throw new IllegalStateException(
                        "No accessible Jira sites found"
                );
            }

            if (resources.size() > 1) {
                log.error("Jira OAuth callback failed: multiple Jira sites returned for tenantId={}, siteCount={}", stateData.tenantId(), resources.size());
                throw new IllegalStateException(
                        "Multiple Jira sites are accessible; site selection is required"
                );
            }

            AtlassianAccessibleResourceResponse resource =
                    resources.get(0);
            log.info("Selected Jira site for OAuth: cloudId={}, name={}, url={}", resource.id(), resource.name(), resource.url());

            JiraIntegration integration = jiraIntegrationService.createFromOAuth(
                    resource.id(),
                    resource.url(),
                    resource.name(),
                    token.accessToken(),
                    token.refreshToken()
            );
            log.info("Jira integration authorized successfully for tenantId={}, cloudId={}, connectionStatus={}",
                    stateData.tenantId(),
                    resource.id(),
                    integration.getConnectionStatus());

            if (integration.getJqlFilter() != null
                    && !integration.getJqlFilter().isBlank()
                    && (integration.getJiraWebhookId() == null || integration.getJiraWebhookId().isBlank())) {
                try {
                    jiraIntegrationService.retryWebhookRegistration(integration.getId());
                } catch (Exception e) {
                    log.warn("Jira OAuth completed but webhook setup is pending/failed for tenantId={}, cloudId={}: {}",
                            stateData.tenantId(),
                            resource.id(),
                            e.getMessage());
                }
            }
            return integration;

        } finally {
            TenantContext.clear();
        }
    }
}
