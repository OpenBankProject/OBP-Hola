package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.client.RestTemplate;

import javax.annotation.Resource;
import javax.servlet.http.HttpSession;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.Map;

@Controller
public class LogoutController {

    @Resource
    private RestTemplate restTemplate;
    @Resource
    private IdentityProviders identityProviders;

    @GetMapping("/logout")
    public String logout(HttpSession session) throws UnsupportedEncodingException {
        // the provider the visitor signed in with, read before the session is gone
        final IdentityProviderConfig identityProviderConfig = identityProviders.current(session);
        final String redirectUri = identityProviderConfig.getRedirectUri();
        final String clientId = identityProviderConfig.getClientId();
        final WellKnown openIDConfiguration = identityProviderConfig.wellKnown();
        String encodeRedirectUri = URLEncoder.encode(redirectUri, "UTF-8");
        final String idToken = SessionData.getIdToken(session);
        final String state = SessionData.getState(session);
        final String refreshToken = SessionData.getRefreshToken(session);
        session.invalidate();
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
                restTemplate.postForObject(revocationEndpoint, request, Map.class);
            }
        }
        final String endSessionEndpoint = openIDConfiguration.getEndSessionEndpoint();
        if (StringUtils.isNoneBlank(endSessionEndpoint, idToken, state)) {
            return "redirect:" + endSessionEndpoint + "?state=" + state + "&post_logout_redirect_uri=" + encodeRedirectUri + "&id_token_hint=" + idToken;
        }
        return "redirect:" + redirectUri + "?post_logout_redirect_uri=" + encodeRedirectUri;
    }
}