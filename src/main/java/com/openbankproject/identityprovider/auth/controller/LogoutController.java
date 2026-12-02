package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import javax.annotation.Resource;
import javax.servlet.http.HttpSession;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.Map;

@Controller
public class LogoutController {
    private static final Logger logger = LoggerFactory.getLogger(LogoutController.class);

    @Resource
    private RestTemplate restTemplate;
    @Resource
    private IdentityProviders identityProviders;

    /**
     * Ends Hola's session, then the provider's where it can. Hola's own logout never depends on the
     * provider: when its configuration cannot be read or it refuses the token revocation, the visitor
     * is still logged out of Hola and sent back to it.
     */
    @GetMapping("/logout")
    public String logout(HttpSession session) throws UnsupportedEncodingException {
        // the provider the visitor signed in with, read before the session is gone
        final IdentityProviderConfig identityProviderConfig = identityProviders.current(session);
        final String redirectUri = identityProviderConfig.getRedirectUri();
        final String clientId = identityProviderConfig.getClientId();
        String encodeRedirectUri = URLEncoder.encode(redirectUri, "UTF-8");
        final String idToken = SessionData.getIdToken(session);
        final String state = SessionData.getState(session);
        final String refreshToken = SessionData.getRefreshToken(session);
        session.invalidate();
        final WellKnown openIDConfiguration = identityProviderConfig.openIdConfigurationOrNull();
        if (openIDConfiguration == null) {
            logger.warn("Logged out of Hola only: the identity provider {} cannot be reached", identityProviderConfig.getId());
            return "redirect:" + redirectUri + "?post_logout_redirect_uri=" + encodeRedirectUri;
        }
        if (StringUtils.isNotBlank(refreshToken)) {
            final String revocationEndpoint = openIDConfiguration.getRevocationEndpoint();
            if (StringUtils.isNotBlank(revocationEndpoint)) {
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
                headers.setAccept(Collections.singletonList(MediaType.APPLICATION_JSON));

                MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
                // Revoking a refresh token also invalidates the access token that was created with it (RFC 7009)
                body.add("token", refreshToken);
                body.add("client_id", clientId);
                identityProviderConfig.addClientAuthentication(body);
                HttpEntity<MultiValueMap<String, String>> request = new HttpEntity<>(body, headers);
                try {
                    restTemplate.postForObject(revocationEndpoint, request, Map.class);
                } catch (RestClientException e) {
                    logger.warn("The identity provider {} did not revoke the refresh token: {}",
                            identityProviderConfig.getId(), e.getMessage());
                }
            }
        }
        final String endSessionEndpoint = openIDConfiguration.getEndSessionEndpoint();
        if (StringUtils.isNoneBlank(endSessionEndpoint, idToken, state)) {
            return "redirect:" + endSessionEndpoint + "?state=" + state + "&post_logout_redirect_uri=" + encodeRedirectUri + "&id_token_hint=" + idToken;
        }
        return "redirect:" + redirectUri + "?post_logout_redirect_uri=" + encodeRedirectUri;
    }
}