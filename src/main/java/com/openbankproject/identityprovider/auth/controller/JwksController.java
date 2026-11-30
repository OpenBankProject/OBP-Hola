package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.Map;

/**
 * Serves the public half of oauth2.jwk_private_key as a JWK Set, so an identity provider that
 * verifies private_key_jwt client assertions and request objects (e.g. Keycloak's "Use JWKS URL")
 * can fetch it. With a client secret the set is empty.
 */
@RestController
public class JwksController {
    @Resource
    private IdentityProviderConfig identityProviderConfig;

    @GetMapping(value = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> jwks() {
        return identityProviderConfig.publicJwkSet();
    }
}
