package com.openbankproject;

import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.jwk.RSAKey;
import com.openbankproject.testsupport.TestCertificates;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The detached JWS (X-JWS-Signature) Hola puts on requests when force_jws asks for it, and the check
 * it makes on a signed response: signature against the certificate in x5c, digest of the body, and a
 * signing time no older than a minute.
 */
class JwsUtilTest {

    private static final String BODY = "{\"amount\":\"1.00\"}";
    private static TestCertificates signer;
    private static TestCertificates stranger;
    private static RSAKey key;

    @BeforeAll
    static void keys() {
        signer = TestCertificates.selfSigned("hola-signer");
        stranger = TestCertificates.selfSigned("someone-else");
        key = new RSAKey.Builder((RSAPublicKey) signer.keyPair.getPublic())
                .privateKey((RSAPrivateKey) signer.keyPair.getPrivate()).build();
    }

    private static Map<String, String> headers() {
        Map<String, String> headers = new HashMap<>();
        headers.put("host", "obp.test");
        headers.put("content-type", "application/json");
        headers.put("psu-ip-address", "198.51.100.4");
        headers.put("psu-geo-location", "GEO:52.506931,13.144558");
        return headers;
    }

    private static String payload(String verb, String url) {
        return "(request-target): " + verb + " " + url + "\n"
                + "host: obp.test\n"
                + "content-type: application/json\n"
                + "psu-ip-address: 198.51.100.4\n"
                + "psu-geo-location: GEO:52.506931,13.144558\n"
                + "digest: " + JwsUtil.createDigestHeaderValue(BODY) + "\n";
    }

    private static String pem(TestCertificates certificates) {
        return "-----BEGIN CERTIFICATE-----" + certificates.x5c() + "-----END CERTIFICATE-----";
    }

    @Test
    @DisplayName("a request signature names the signed headers and carries the certificate, sigT and b64=false")
    void signatureHeader() throws Exception {
        String jws = JwsUtil.createJwsSignature(key, signer.x5c(), "post", "/berlin-group/v1.3/consents", headers(), BODY);

        assertThat(jws.split("\\.")).hasSize(3);
        assertThat(jws.split("\\.")[1]).as("the payload is detached").isEmpty();
        JWSObject parsed = JWSObject.parse(jws);
        assertThat(parsed.getHeader().isBase64URLEncodePayload()).isFalse();
        assertThat(parsed.getHeader().getCriticalParams()).containsExactlyInAnyOrder("b64", "sigT", "sigD");
        assertThat(parsed.getHeader().getX509CertChain().get(0).toString()).isEqualTo(signer.x5c());
        assertThat(parsed.getHeader().getCustomParam("sigD").toString())
                .contains("(request-target)", "host", "content-type", "psu-ip-address", "psu-geo-location", "digest");
        String sigT = (String) parsed.getHeader().getCustomParam("sigT");
        assertThat(ZonedDateTime.parse(sigT)).isBetween(ZonedDateTime.now(ZoneOffset.UTC).minusSeconds(5),
                ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(1));
    }

    @Test
    @DisplayName("a fresh signature over the rebuilt payload, with the right digest, verifies")
    void roundTrip() throws Exception {
        String jws = JwsUtil.createJwsSignature(key, signer.x5c(), "post", "/berlin-group/v1.3/consents", headers(), BODY);
        String sigT = (String) JWSObject.parse(jws).getHeader().getCustomParam("sigT");

        assertThat(JwsUtil.verifyJwsSignature(sigT, BODY, jws, JwsUtil.createDigestHeaderValue(BODY), pem(signer),
                payload("post", "/berlin-group/v1.3/consents"))).isTrue();
    }

    @Test
    @DisplayName("another signer's certificate, another payload, another body, a stale or future sigT all fail")
    void failures() throws Exception {
        String jws = JwsUtil.createJwsSignature(key, signer.x5c(), "post", "/berlin-group/v1.3/consents", headers(), BODY);
        String sigT = (String) JWSObject.parse(jws).getHeader().getCustomParam("sigT");
        String digest = JwsUtil.createDigestHeaderValue(BODY);
        String payload = payload("post", "/berlin-group/v1.3/consents");
        DateTimeFormatter iso = DateTimeFormatter.ISO_ZONED_DATE_TIME;

        assertThat(JwsUtil.verifyJwsSignature(sigT, BODY, jws, digest, pem(stranger), payload)).isFalse();
        assertThat(JwsUtil.verifyJwsSignature(sigT, BODY, jws, digest, pem(signer), payload("get", "/other"))).isFalse();
        assertThat(JwsUtil.verifyJwsSignature(sigT, "{\"amount\":\"9.00\"}", jws, digest, pem(signer), payload)).isFalse();
        assertThat(JwsUtil.verifyJwsSignature(ZonedDateTime.now(ZoneOffset.UTC).minusMinutes(2).format(iso),
                BODY, jws, digest, pem(signer), payload)).isFalse();
        assertThat(JwsUtil.verifyJwsSignature(ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(2).format(iso),
                BODY, jws, digest, pem(signer), payload)).isFalse();
        assertThat(JwsUtil.verifyJwsSignature(sigT, BODY, "not-a-jws", digest, pem(signer), payload)).isFalse();
    }

    @Test
    @DisplayName("a response without a signing time, or with one that is not a date, fails verification instead of throwing")
    void missingSigningTime() throws Exception {
        String jws = JwsUtil.createJwsSignature(key, signer.x5c(), "post", "/berlin-group/v1.3/consents", headers(), BODY);
        String digest = JwsUtil.createDigestHeaderValue(BODY);
        String payload = payload("post", "/berlin-group/v1.3/consents");

        assertThat(JwsUtil.verifyJwsSignature("", BODY, jws, digest, pem(signer), payload)).isFalse();
        assertThat(JwsUtil.verifyJwsSignature("yesterday", BODY, jws, digest, pem(signer), payload)).isFalse();
        assertThat(JwsUtil.verifyJwsSignature(null, BODY, "", "", pem(signer), "")).isFalse();
    }

    @Test
    @DisplayName("the Digest header is SHA-256 of the body, base64, and is checked exactly")
    void digest() {
        assertThat(JwsUtil.computeDigest("")).isEqualTo("47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=");
        assertThat(JwsUtil.createDigestHeaderValue("")).isEqualTo("SHA-256=47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=");
        assertThat(JwsUtil.verifyDigestHeader(JwsUtil.createDigestHeaderValue(BODY), BODY)).isTrue();
        assertThat(JwsUtil.verifyDigestHeader(JwsUtil.createDigestHeaderValue(BODY), BODY + " ")).isFalse();
        assertThat(JwsUtil.getCriticalHeaders()).containsExactly("b64");
        assertThat(JwsUtil.getDeferredCriticalHeaders()).containsExactlyInAnyOrder("sigT", "sigD");
    }
}
