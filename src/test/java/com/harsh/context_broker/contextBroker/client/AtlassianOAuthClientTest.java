package com.harsh.context_broker.contextBroker.client;

import com.harsh.context_broker.contextBroker.config.jiraoauth.JiraOAuthProperties;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.AtlassianAccessibleResourceResponse;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.JiraWebhookRegistrationRequest;
import com.harsh.context_broker.contextBroker.dto.oauth.jira.JiraWebhookRegistrationResponse;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.StreamingHttpOutputMessage;
import org.springframework.web.client.RestClient;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AtlassianOAuthClientTest {

    @Test
    void shouldGetAccessibleResourcesSuccessfully() {
        JiraOAuthProperties properties = new JiraOAuthProperties();
        RestClient mockApi = mock(RestClient.class);
        RestClient mockAuth = mock(RestClient.class);

        List<AtlassianAccessibleResourceResponse> list = List.of(
                new AtlassianAccessibleResourceResponse("id", "name", "baseUrl", List.of("scopes"), "avatar")
        );

        @SuppressWarnings({"rawtypes", "unchecked"})
        RestClient.RequestHeadersUriSpec uriSpec = mock(RestClient.RequestHeadersUriSpec.class);
        @SuppressWarnings({"rawtypes", "unchecked"})
        RestClient.RequestHeadersSpec headersSpec = mock(RestClient.RequestHeadersSpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);
        when(mockApi.get()).thenReturn(uriSpec);
        when(uriSpec.uri("/oauth/token/accessible-resources")).thenReturn(headersSpec);
        when(headersSpec.header(eq("Authorization"), any())).thenReturn(headersSpec);
        when(headersSpec.header(eq("Accept"), any())).thenReturn(headersSpec);
        when(headersSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.body(any(ParameterizedTypeReference.class))).thenReturn(list);

        AtlassianOAuthClient client = new AtlassianOAuthClient(properties, mockAuth, mockApi);
        List<AtlassianAccessibleResourceResponse> result = client.getAccessibleResources("token123");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).id()).isEqualTo("id");
    }

    @Test
    void shouldRejectEmptyAccessibleResourcesResponse() {
        JiraOAuthProperties properties = new JiraOAuthProperties();
        RestClient mockApi = mock(RestClient.class);
        RestClient mockAuth = mock(RestClient.class);

        @SuppressWarnings({"rawtypes", "unchecked"})
        RestClient.RequestHeadersUriSpec uriSpec = mock(RestClient.RequestHeadersUriSpec.class);
        @SuppressWarnings({"rawtypes", "unchecked"})
        RestClient.RequestHeadersSpec headersSpec = mock(RestClient.RequestHeadersSpec.class);
        RestClient.ResponseSpec responseSpec = mock(RestClient.ResponseSpec.class);
        when(mockApi.get()).thenReturn(uriSpec);
        when(uriSpec.uri("/oauth/token/accessible-resources")).thenReturn(headersSpec);
        when(headersSpec.header(eq("Authorization"), any())).thenReturn(headersSpec);
        when(headersSpec.header(eq("Accept"), any())).thenReturn(headersSpec);
        when(headersSpec.retrieve()).thenReturn(responseSpec);
        when(responseSpec.body(any(ParameterizedTypeReference.class))).thenReturn(null);

        AtlassianOAuthClient client = new AtlassianOAuthClient(properties, mockAuth, mockApi);

        assertThatThrownBy(() -> client.getAccessibleResources("token123"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Atlassian accessible-resources returned an empty response");
    }

    @Test
    void shouldSerializeWebhookRequestWithJqlFilterInActualHttpBody() {
        JiraOAuthProperties properties = new JiraOAuthProperties();
        RestClient mockApi = mock(RestClient.class);
        RestClient mockAuth = mock(RestClient.class);

        JiraWebhookRegistrationRequest request = new JiraWebhookRegistrationRequest(
                "https://example.com/incoming/jira",
                List.of(new JiraWebhookRegistrationRequest.WebhookDetails(
                        "project = CAUS",
                        List.of("jira:issue_created")
                ))
        );
        String responseBody = "{\"webhookRegistrationResult\":[{\"createdWebhookId\":123}]}";

        @SuppressWarnings({"rawtypes", "unchecked"})
        RestClient.RequestBodyUriSpec postUriSpec = mock(RestClient.RequestBodyUriSpec.class);
        @SuppressWarnings({"rawtypes", "unchecked"})
        RestClient.RequestBodySpec bodySpec = mock(RestClient.RequestBodySpec.class);
        @SuppressWarnings({"rawtypes", "unchecked"})
        RestClient.RequestHeadersSpec headersSpec = mock(RestClient.RequestHeadersSpec.class);
        when(mockApi.post()).thenReturn(postUriSpec);
        when(postUriSpec.uri("/ex/jira/{cloudId}/rest/api/3/webhook", "cloud-123")).thenReturn(bodySpec);
        when(bodySpec.header(eq("Authorization"), any())).thenReturn(bodySpec);
        when(bodySpec.contentType(any(org.springframework.http.MediaType.class))).thenReturn(bodySpec);
        when(bodySpec.body(argThat((StreamingHttpOutputMessage.Body body) -> {
            try {
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                body.writeTo(output);
                return output.toString(StandardCharsets.UTF_8).contains("\"jqlFilter\":\"project = CAUS\"");
            } catch (Exception e) {
                return false;
            }
        }))).thenReturn(bodySpec);
        when(bodySpec.exchange(any())).thenReturn(responseBody);

        AtlassianOAuthClient client = new AtlassianOAuthClient(properties, mockAuth, mockApi);
        JiraWebhookRegistrationResponse response = client.registerWebhooks("cloud-123", "access-token", request);

        assertThat(response.webhookRegistrationResult()).hasSize(1);
        assertThat(response.webhookRegistrationResult().get(0).createdWebhookId()).isEqualTo(123L);
    }
}
