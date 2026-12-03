package com.openbankproject;

import org.apache.http.HttpVersion;
import org.apache.http.message.BasicHttpEntityEnclosingRequest;
import org.apache.http.message.BasicHttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * The call log is shown to whoever holds the session, on main.html and index_bg.html. Hola's own
 * credentials and the tokens it is issued pass through the same calls, so they must be gone from the
 * entry before it is stored; everything else stays readable.
 */
class RequestResponseLoggerTest {

    private RedisService redisService;
    private RequestResponseLogger logger;

    @BeforeEach
    void setUp() {
        redisService = mock(RedisService.class);
        logger = new RequestResponseLogger();
        ReflectionTestUtils.setField(logger, "redisService", redisService);
    }

    private String stored() {
        ArgumentCaptor<String> value = ArgumentCaptor.forClass(String.class);
        verify(redisService).saveLogToRedis(anyString(), value.capture());
        return value.getValue();
    }

    @Test
    @DisplayName("a token request is logged without Hola's bearer token, client secret or client assertion")
    void requestCredentialsAreRedacted() {
        BasicHttpEntityEnclosingRequest request =
                new BasicHttpEntityEnclosingRequest("POST", "http://idp.test/token", HttpVersion.HTTP_1_1);
        request.addHeader("Authorization", "Bearer hola-client-token");
        request.addHeader("Consent-Id", "consent-1");
        String body = "grant_type=client_credentials&client_id=hola&client_secret=the-secret"
                + "&client_assertion_type=urn%3Aietf%3Aparams%3Aoauth%3Aclient-assertion-type%3Ajwt-bearer"
                + "&client_assertion=eyJhbGciOiJFUzI1NiJ9.e30.sig";

        logger.saveRequestInfoToRedis(request, body);

        String entry = stored();
        assertThat(entry).doesNotContain("hola-client-token", "the-secret", "eyJhbGciOiJFUzI1NiJ9.e30.sig");
        assertThat(entry).contains("Authorization: Bearer [REDACTED]", "client_secret=[REDACTED]",
                "client_assertion=[REDACTED]", "grant_type=client_credentials", "client_id=hola",
                "client_assertion_type=urn", "Consent-Id: consent-1", "POST http://idp.test/token");
    }

    @Test
    @DisplayName("a token response is logged without the tokens it carries")
    void responseTokensAreRedacted() {
        BasicHttpResponse response = new BasicHttpResponse(HttpVersion.HTTP_1_1, 200, "OK");
        response.addHeader("Content-Type", "application/json");
        String body = "{\"access_token\":\"at-value\", \"refresh_token\" : \"rt-value\",\"id_token\":\"it-value\","
                + "\"token_type\":\"Bearer\",\"expires_in\":300}";

        logger.saveResponseInfoToRedis(response, body);

        String entry = stored();
        assertThat(entry).doesNotContain("at-value", "rt-value", "it-value");
        assertThat(entry).contains("\"access_token\":\"[REDACTED]\"", "\"refresh_token\":\"[REDACTED]\"",
                "\"id_token\":\"[REDACTED]\"", "\"token_type\":\"Bearer\"", "\"expires_in\":300",
                "Content-Type: application/json", "200 OK");
    }

    @Test
    @DisplayName("an ordinary OBP-API call is logged as it was")
    void ordinaryCallIsUnchanged() {
        BasicHttpResponse response = new BasicHttpResponse(HttpVersion.HTTP_1_1, 200, "OK");
        String body = "{\"accounts\":[{\"id\":\"acc-1\",\"label\":\"tokens and secrets\"}]}";

        logger.saveResponseInfoToRedis(response, body);

        assertThat(stored()).contains(body);
    }

    @Test
    @DisplayName("a credential header without a scheme, or with no value, is still redacted; no headers log as nothing")
    void headerEdgeCases() {
        org.apache.http.Header[] headers = {
                new org.apache.http.message.BasicHeader("proxy-authorization", "opaque-credential"),
                new org.apache.http.message.BasicHeader("AUTHORIZATION", null),
                new org.apache.http.message.BasicHeader("X-Request-ID", "r-1"),
        };
        assertThat(RequestResponseLogger.redactHeaders(headers))
                .isEqualTo("proxy-authorization: [REDACTED]; AUTHORIZATION: [REDACTED]; X-Request-ID: r-1");
        assertThat(RequestResponseLogger.redactHeaders(null)).isEmpty();
    }

    @Test
    @DisplayName("an empty or missing body is logged as it is, and a secret at the start of a form is redacted")
    void bodyEdgeCases() {
        assertThat(RequestResponseLogger.redactBody(null)).isNull();
        assertThat(RequestResponseLogger.redactBody("")).isEmpty();
        assertThat(RequestResponseLogger.redactBody("refresh_token=rt$1&grant_type=refresh_token"))
                .isEqualTo("refresh_token=[REDACTED]&grant_type=refresh_token");
        assertThat(RequestResponseLogger.redactBody("{\"id_token\":\"a\\\"b\"}"))
                .isEqualTo("{\"id_token\":\"[REDACTED]\"}");
    }

    @Test
    @DisplayName("inside a request the entry is stored under the session's id")
    void entryIsKeyedBySession() {
        org.springframework.mock.web.MockHttpServletRequest servletRequest = new org.springframework.mock.web.MockHttpServletRequest();
        servletRequest.setSession(new org.springframework.mock.web.MockHttpSession(null, "session-under-test"));
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(servletRequest));
        try {
            logger.saveResponseInfoToRedis(new BasicHttpResponse(HttpVersion.HTTP_1_1, 204, "No Content"), "");
            verify(redisService).saveLogToRedis(org.mockito.ArgumentMatchers.eq("log-entry-for-session-id: session-under-test"),
                    org.mockito.ArgumentMatchers.contains("=== Session ID: session-under-test"));
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }
}
