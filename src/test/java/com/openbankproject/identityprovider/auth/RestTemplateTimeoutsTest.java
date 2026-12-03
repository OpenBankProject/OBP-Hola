package com.openbankproject.identityprovider.auth;

import org.apache.http.client.config.RequestConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every outbound call, the identity provider's discovery document included, gives up after a bounded
 * time: a provider that accepts connections and never answers must not hold a page, or the lock the
 * other visitors wait behind, for ever.
 */
class RestTemplateTimeoutsTest {

    @Test
    @DisplayName("the shared RestTemplate has connect and read timeouts")
    void outboundCallsAreBounded() throws Exception {
        RestTemplate restTemplate = new RestTemplateConfig().restTemplate();

        RequestConfig config = (RequestConfig) ReflectionTestUtils.getField(restTemplate.getRequestFactory(), "requestConfig");
        assertEquals(5_000, config.getConnectTimeout());
        assertEquals(30_000, config.getSocketTimeout());
    }
}
