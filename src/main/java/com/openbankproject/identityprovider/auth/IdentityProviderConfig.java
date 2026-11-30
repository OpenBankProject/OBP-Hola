package com.openbankproject.identityprovider.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.bc.BouncyCastleProviderSingleton;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.security.Security;
import java.text.ParseException;
import java.util.Collections;
import java.util.Date;
import java.util.Map;
import java.util.UUID;

/**
 * The OpenID Connect provider Hola signs in with: OBP-OIDC by default, or any other standard
 * provider such as Keycloak, selected by oauth2.public_url.
 *
 * The client authenticates at the token endpoint either with a client secret (oauth2.client_secret)
 * or with a signed JWT (private_key_jwt, RFC 7523) made with oauth2.jwk_private_key. Exactly one of
 * the two must be set. With private_key_jwt the public half of the key is served at
 * /.well-known/jwks.json so the provider can fetch it, and the authorization parameters are also
 * sent as a signed request object.
 */
@Configuration
public class IdentityProviderConfig {
    private static final Logger log = LoggerFactory.getLogger(IdentityProviderConfig.class);
    private static final String JWT_BEARER_ASSERTION_TYPE = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";

    @Value("${oauth2.public_url:http://localhost:9000/obp-oidc}/.well-known/openid-configuration")
    private String wellKnownUrl;

    @Value("${oauth2.client_id}")
    private String clientId;

    @Value("${oauth2.client_secret:}")
    private String clientSecret;

    @Value("${oauth2.jwk_private_key:}")
    private String jwkPrivateKey;

    @Value("${oauth2.jws_alg:ES256}")
    private String jwsAlg;

    @Resource
    private RestTemplate restTemplate;

    private JWSSigner jwsSigner;

    private JWK jwk;

    private WellKnown openIDConfiguration;

    @PostConstruct
    private void initiate() throws ParseException, JOSEException {
        if (StringUtils.isNotBlank(clientSecret) == StringUtils.isNotBlank(jwkPrivateKey)) {
            throw new IllegalStateException(
                    "Set exactly one of oauth2.client_secret and oauth2.jwk_private_key: the client authenticates with one or the other.");
        }
        if (StringUtils.isNotBlank(jwkPrivateKey)) {
            JWK parsed = JWK.parse(jwkPrivateKey);
            if (!parsed.isPrivate()) {
                throw new IllegalStateException("oauth2.jwk_private_key must be a private JWK.");
            }
            jwk = withKeyId(parsed);
            if (jwsAlg.startsWith("ES")) {
                jwsSigner = new ECDSASigner((ECKey) jwk);
            } else {
                jwsSigner = new RSASSASigner((RSAKey) jwk);
            }
            if (jwsAlg.startsWith("PS")) {
                Security.addProvider(BouncyCastleProviderSingleton.getInstance());
            }
        }
        openIDConfiguration = restTemplate.getForObject(wellKnownUrl, WellKnown.class);
        log.info("Loaded OpenID configuration from {}; client authentication: {}",
                wellKnownUrl, usesPrivateKeyJwt() ? "private_key_jwt (" + jwsAlg + ")" : "client_secret");
    }

    /** A key without a kid gets its RFC 7638 thumbprint, so the provider can pick it out of the JWKS. */
    private static JWK withKeyId(JWK key) throws JOSEException {
        if (StringUtils.isNotBlank(key.getKeyID())) {
            return key;
        }
        if (key instanceof ECKey) {
            return new ECKey.Builder((ECKey) key).keyIDFromThumbprint().build();
        }
        if (key instanceof RSAKey) {
            return new RSAKey.Builder((RSAKey) key).keyIDFromThumbprint().build();
        }
        throw new IllegalStateException("oauth2.jwk_private_key must be an EC or RSA key.");
    }

    @Bean
    public WellKnown openIDConfiguration() {
        return this.openIDConfiguration;
    }

    /** Whether the client authenticates with private_key_jwt rather than a client secret. */
    public boolean usesPrivateKeyJwt() {
        return jwk != null;
    }

    /** The public key set served at /.well-known/jwks.json; empty when a client secret is used. */
    public Map<String, Object> publicJwkSet() {
        if (jwk == null) {
            return Collections.singletonMap("keys", Collections.emptyList());
        }
        return new JWKSet(jwk.toPublicJWK()).toJSONObject();
    }

    /** Add the client's credentials to a token, revocation or other token-endpoint-style request body. */
    public void addClientAuthentication(MultiValueMap<String, String> body) {
        if (usesPrivateKeyJwt()) {
            body.add("client_assertion_type", JWT_BEARER_ASSERTION_TYPE);
            body.add("client_assertion", buildClientAssertion());
        } else {
            body.add("client_secret", clientSecret);
        }
    }

    /**
     * The client_assertion for private_key_jwt (RFC 7523 section 3): iss and sub are the client_id,
     * aud is the token endpoint, and it is valid for one minute.
     */
    public String buildClientAssertion() {
        Date now = new Date();
        JWTClaimsSet claimsSet = new JWTClaimsSet.Builder()
                .issuer(clientId)
                .subject(clientId)
                .audience(openIDConfiguration.getTokenEndpoint())
                .jwtID(UUID.randomUUID().toString())
                .issueTime(now)
                .expirationTime(new Date(now.getTime() + 60 * 1000))
                .build();
        return signClaims(claimsSet);
    }

    /**
     * With private_key_jwt, add a signed request object (RFC 9101) carrying every authorization
     * parameter already in queryParam, consent_id and the PKCE challenge included. The query values
     * are URL-encoded, so they are decoded before being signed. Does nothing for a client-secret client.
     */
    public void addRequestObject(Map<String, String> queryParam) {
        if (!usesPrivateKeyJwt()) {
            return;
        }
        Date now = new Date();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(clientId)
                .audience(openIDConfiguration.getIssuer())
                .issueTime(now)
                .expirationTime(new Date(now.getTime() + 60 * 1000))
                .jwtID(UUID.randomUUID().toString());
        for (Map.Entry<String, String> entry : queryParam.entrySet()) {
            claims.claim(entry.getKey(), decode(entry.getValue()));
        }
        queryParam.put("request", signClaims(claims.build()));
    }

    private static String decode(String value) {
        try {
            return value == null ? null : URLDecoder.decode(value, "UTF-8");
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private String signClaims(JWTClaimsSet claimsSet) {
        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.parse(jwsAlg))
                        .keyID(jwk.getKeyID())
                        .build(),
                claimsSet);
        try {
            jwt.sign(jwsSigner);
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot sign with oauth2.jwk_private_key", e);
        }
        return jwt.serialize();
    }
}
