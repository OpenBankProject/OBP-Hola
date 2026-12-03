package com.openbankproject.testsupport;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;

/** id_tokens as an OpenID Connect provider issues them, for the authorisation callback. */
public final class IdTokens {

    private IdTokens() {
    }

    /** The parts of an id_token a test varies; anything left null is not put in the token. */
    public static final class Claims {
        public String issuer;
        public String clientId;
        public String nonce;
        public String code;
        public String state;
        public String accessToken;
        public String consentId;
        public Date expiration = new Date(System.currentTimeMillis() + 300_000);
    }

    /** Signs RS256 with the key; the client is named in azp, as OBP-OIDC does. */
    public static String sign(RSAKey key, Claims c) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(c.issuer)
                .subject("psu-under-test")
                .audience("http://psu-provider.test")
                .claim("azp", c.clientId)
                .expirationTime(c.expiration);
        if (c.nonce != null) {
            claims.claim("nonce", c.nonce);
        }
        if (c.code != null) {
            claims.claim("c_hash", halfHash(c.code));
        }
        if (c.state != null) {
            claims.claim("s_hash", halfHash(c.state));
        }
        if (c.accessToken != null) {
            claims.claim("at_hash", halfHash(c.accessToken));
        }
        if (c.consentId != null) {
            claims.claim("consent_id", c.consentId);
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    /** The left half of the SHA-256 of the value, base64url: c_hash, s_hash and at_hash for RS256. */
    public static String halfHash(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest, digest.length / 2));
    }
}
