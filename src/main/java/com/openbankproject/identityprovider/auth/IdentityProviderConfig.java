package com.openbankproject.identityprovider.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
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
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.security.Security;
import java.text.ParseException;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One OpenID Connect provider Hola can sign in with, for example OBP-OIDC or Keycloak. IdentityProviders
 * builds one per configured provider and hands out the one the visitor chose.
 *
 * The client authenticates at the token endpoint either with a client secret (client_secret) or with a
 * signed JWT (private_key_jwt, RFC 7523) made with jwk_private_key. Exactly one of the two must be set.
 * With private_key_jwt the public half of the key is served at /.well-known/jwks.json so the provider
 * can fetch it, and the authorization parameters are also sent as a signed request object.
 */
public class IdentityProviderConfig {
    private static final Logger log = LoggerFactory.getLogger(IdentityProviderConfig.class);
    private static final String JWT_BEARER_ASSERTION_TYPE = "urn:ietf:params:oauth:client-assertion-type:jwt-bearer";
    /** After a failed fetch of the well-known document, wait this long before trying again. */
    private static final long RETRY_AFTER_MILLIS = 10_000;

    /** The key the visitor's choice is stored under, and the value used in URLs and property names. */
    private String id = "default";

    /** What the visitor sees in the "Sign in with" dialog. */
    private String name = "OpenID Connect";

    private String wellKnownUrl = "http://localhost:9000/obp-oidc/.well-known/openid-configuration";

    private String clientId;

    private String clientSecret = "";

    private String jwkPrivateKey = "";

    private String jwsAlg = "ES256";

    /** Where this provider sends the browser back to after sign-in (Hola's /main.html). */
    private String redirectUri;

    private RestTemplate restTemplate;

    private JWSSigner jwsSigner;

    private JWK jwk;

    private volatile WellKnown openIDConfiguration;

    private volatile long lastFailedFetch;

    public IdentityProviderConfig() {
    }

    public IdentityProviderConfig(String id, String name, String publicUrl, String clientId, String clientSecret,
                                  String jwkPrivateKey, String jwsAlg, String redirectUri, RestTemplate restTemplate) {
        this.id = id;
        this.name = name;
        this.wellKnownUrl = StringUtils.removeEnd(publicUrl, "/") + "/.well-known/openid-configuration";
        this.clientId = clientId;
        this.clientSecret = StringUtils.defaultString(clientSecret);
        this.jwkPrivateKey = StringUtils.defaultString(jwkPrivateKey);
        this.jwsAlg = StringUtils.defaultIfBlank(jwsAlg, "ES256");
        this.redirectUri = redirectUri;
        this.restTemplate = restTemplate;
    }

    /** Check the client settings, read the client key, and fetch the provider's OpenID configuration. */
    void initiate() throws ParseException, JOSEException {
        validate();
        loadOpenIdConfiguration();
    }

    /** Check the client settings and read the client key, without calling the provider. */
    void validate() throws ParseException, JOSEException {
        if (StringUtils.isBlank(clientId)) {
            throw new IllegalStateException("Identity provider " + id + " has no client_id.");
        }
        if (StringUtils.isNotBlank(clientSecret) == StringUtils.isNotBlank(jwkPrivateKey)) {
            throw new IllegalStateException("Identity provider " + id
                    + ": set exactly one of client_secret and jwk_private_key: the client authenticates with one or the other.");
        }
        if (StringUtils.isNotBlank(jwkPrivateKey)) {
            JWK parsed = JWK.parse(jwkPrivateKey);
            if (!parsed.isPrivate()) {
                throw new IllegalStateException("Identity provider " + id + ": jwk_private_key must be a private JWK.");
            }
            jwk = withKeyId(parsed);
            JWSAlgorithm alg = JWSAlgorithm.parse(jwsAlg);
            if (jwk instanceof ECKey && JWSAlgorithm.Family.EC.contains(alg)) {
                jwsSigner = new ECDSASigner((ECKey) jwk);
            } else if (jwk instanceof RSAKey && JWSAlgorithm.Family.RSA.contains(alg)) {
                jwsSigner = new RSASSASigner((RSAKey) jwk);
            } else {
                throw new IllegalStateException("Identity provider " + id + ": jws_alg " + jwsAlg + " does not fit the "
                        + jwk.getKeyType() + " key in jwk_private_key");
            }
            if (!jwsSigner.supportedJWSAlgorithms().contains(alg)) {
                throw new IllegalStateException("Identity provider " + id + ": jws_alg " + jwsAlg + " cannot be used with this key");
            }
            if (jwsAlg.startsWith("PS")) {
                Security.addProvider(BouncyCastleProviderSingleton.getInstance());
            }
        }
    }

    /** Fetch the provider's OpenID configuration; throws when it cannot be read. */
    synchronized void loadOpenIdConfiguration() {
        openIDConfiguration = restTemplate.getForObject(wellKnownUrl, WellKnown.class);
        lastFailedFetch = 0;
        log.info("Loaded OpenID configuration of {} from {}; client authentication: {}",
                id, wellKnownUrl, usesPrivateKeyJwt() ? "private_key_jwt (" + jwsAlg + ")" : "client_secret");
    }

    /**
     * The provider's OpenID configuration, fetched on first use when it was not available at startup
     * (a provider that was down then is picked up once it is up), or null while it cannot be read.
     */
    public WellKnown openIdConfigurationOrNull() {
        WellKnown loaded = openIDConfiguration;
        if (loaded != null || !retryDue()) {
            return loaded;
        }
        synchronized (this) {
            // Checked again under the lock: visitors who queued behind a fetch that just failed take
            // that failure instead of each trying again.
            if (openIDConfiguration == null && retryDue()) {
                try {
                    loadOpenIdConfiguration();
                } catch (RuntimeException e) {
                    lastFailedFetch = System.currentTimeMillis();
                    log.warn("Cannot read the OpenID configuration of {} at {}: {}", id, wellKnownUrl, e.getMessage());
                }
            }
            return openIDConfiguration;
        }
    }

    private boolean retryDue() {
        return System.currentTimeMillis() - lastFailedFetch > RETRY_AFTER_MILLIS;
    }

    /** The provider's OpenID configuration; fails with a readable message when the provider is not reachable. */
    public WellKnown wellKnown() {
        WellKnown loaded = openIdConfigurationOrNull();
        if (loaded == null) {
            throw new IllegalStateException("The identity provider " + name + " cannot be reached at " + wellKnownUrl);
        }
        return loaded;
    }

    public boolean isAvailable() {
        return openIdConfigurationOrNull() != null;
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getClientId() {
        return clientId;
    }

    public String getRedirectUri() {
        return redirectUri;
    }

    public String getWellKnownUrl() {
        return wellKnownUrl;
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
        throw new IllegalStateException("jwk_private_key must be an EC or RSA key.");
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
                .audience(wellKnown().getTokenEndpoint())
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
                .audience(wellKnown().getIssuer())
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

    /**
     * Check an id_token that came back through the browser before anything in it is trusted: its
     * signature against the provider's jwks_uri, its issuer, that it was issued to this client
     * (aud, or azp -- OBP-OIDC puts the client in azp), that it has not expired, and that it carries
     * the nonce this session sent.
     *
     * @throws IllegalArgumentException with the reason when any check fails
     */
    public JWTClaimsSet verifyIdToken(String idToken, String expectedNonce) {
        final SignedJWT jwt;
        final JWTClaimsSet claims;
        try {
            jwt = SignedJWT.parse(idToken);
            claims = jwt.getJWTClaimsSet();
        } catch (ParseException e) {
            throw new IllegalArgumentException("the id_token is not a signed JWT");
        }
        JWK key = idTokenKey(jwt.getHeader().getKeyID(), false);
        if (key == null) {
            key = idTokenKey(jwt.getHeader().getKeyID(), true); // the provider may have rotated its keys
        }
        if (key == null) {
            throw new IllegalArgumentException("no key in the provider's JWKS matches the id_token");
        }
        try {
            final JWSVerifier verifier;
            if (key instanceof RSAKey) {
                verifier = new RSASSAVerifier((RSAKey) key);
            } else if (key instanceof ECKey) {
                verifier = new ECDSAVerifier((ECKey) key);
            } else {
                throw new IllegalArgumentException("unsupported id_token key type " + key.getKeyType());
            }
            if (!jwt.verify(verifier)) {
                throw new IllegalArgumentException("the id_token signature is invalid");
            }
        } catch (JOSEException e) {
            throw new IllegalArgumentException("the id_token signature cannot be checked: " + e.getMessage());
        }
        if (!StringUtils.equals(wellKnown().getIssuer(), claims.getIssuer())) {
            throw new IllegalArgumentException("the id_token was issued by " + claims.getIssuer());
        }
        Object azp = claims.getClaim("azp");
        if (!(claims.getAudience() != null && claims.getAudience().contains(clientId)) && !clientId.equals(azp)) {
            throw new IllegalArgumentException("the id_token was not issued to this client");
        }
        Date expiration = claims.getExpirationTime();
        if (expiration == null || expiration.before(new Date(System.currentTimeMillis() - 60 * 1000))) {
            throw new IllegalArgumentException("the id_token has expired");
        }
        if (StringUtils.isNotBlank(expectedNonce) && !expectedNonce.equals(claims.getClaim("nonce"))) {
            throw new IllegalArgumentException("the id_token nonce does not match this session");
        }
        return claims;
    }

    private volatile JWKSet idTokenKeys;

    private JWK idTokenKey(String keyId, boolean refresh) {
        if (refresh || idTokenKeys == null) {
            String jwksUri = wellKnown().getJwksUri();
            if (StringUtils.isBlank(jwksUri)) {
                throw new IllegalArgumentException("the provider publishes no jwks_uri to check the id_token against");
            }
            try {
                idTokenKeys = JWKSet.parse(restTemplate.getForObject(jwksUri, String.class));
            } catch (ParseException e) {
                throw new IllegalArgumentException("the provider's JWKS cannot be read");
            }
        }
        List<JWK> keys = idTokenKeys.getKeys();
        if (StringUtils.isBlank(keyId)) {
            return keys.size() == 1 ? keys.get(0) : null;
        }
        return idTokenKeys.getKeyByKeyId(keyId);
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
            throw new IllegalStateException("Cannot sign with the jwk_private_key of identity provider " + id, e);
        }
        return jwt.serialize();
    }
}
