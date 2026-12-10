package com.openbankproject.identityprovider.auth;

import com.openbankproject.RequestResponseLogger;
import com.openbankproject.RedisService;
import com.openbankproject.testsupport.FakeUpstream;
import com.openbankproject.testsupport.TestCertificates;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.Signature;
import java.time.Instant;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * With berlin_group.signing.* set, every Berlin Group call carries the headers OBP-API's Berlin Group
 * checks make mandatory, signed the way OBP-API verifies them; other calls are left alone.
 */
class BerlinGroupSigningHttpTest {

    private static final Pattern SIGNATURE = Pattern.compile(
            "keyId=\"([^\"]*)\",algorithm=\"rsa-sha256\",headers=\"([^\"]*)\",signature=\"([^\"]*)\"");
    private static final String UUID = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    private static TestCertificates tpp;
    private static Path keyFile;
    private static Path certificateFile;

    private FakeUpstream upstream;

    @BeforeAll
    static void files() throws IOException {
        tpp = TestCertificates.selfSigned("hola-tpp");
        Path target = Paths.get("target");
        Files.createDirectories(target);
        Path dir = Files.createTempDirectory(target, "bg-signing-http");
        keyFile = dir.resolve("tpp-key.pem");
        Files.write(keyFile, ("-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(tpp.keyPair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n").getBytes(StandardCharsets.US_ASCII));
        certificateFile = dir.resolve("tpp.pem");
        Files.write(certificateFile, Base64.getDecoder().decode(new BerlinGroupSigner(tpp.keyPair.getPrivate(), tpp.certificate).certificateHeader()));
    }

    @BeforeEach
    void start() {
        upstream = FakeUpstream.start();
    }

    @AfterEach
    void stop() {
        upstream.close();
    }

    private static RestTemplateConfig config(String keyPath, String certificatePath) {
        RestTemplateConfig config = new RestTemplateConfig();
        RequestResponseLogger logger = new RequestResponseLogger();
        ReflectionTestUtils.setField(logger, "redisService", mock(RedisService.class));
        ReflectionTestUtils.setField(config, "requestResponseLogger", logger);
        ReflectionTestUtils.setField(config, "berlinGroupSigningKeyPath", keyPath);
        ReflectionTestUtils.setField(config, "berlinGroupSigningCertificatePath", certificatePath);
        config.loadBerlinGroupSigner();
        return config;
    }

    private static RestTemplateConfig signing() {
        return config(keyFile.toString(), certificateFile.toString());
    }

    @Test
    @DisplayName("a Berlin Group consent request gets all the mandatory headers, and its signature verifies")
    void consentRequestIsSigned() throws Exception {
        upstream.on("POST", "/berlin-group/v1.3/consents", 201, "{\"consentId\":\"c1\"}");
        RestTemplate restTemplate = signing().restTemplate();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth("client-token");
        headers.add("TPP-Redirect-URI", "https://hola.example.com/main.html");
        headers.add("TPP-Nok-Redirect-URI", "https://hola.example.com/main.html");
        String body = "{\"access\":{\"accounts\":[]},\"recurringIndicator\":false}";

        restTemplate.exchange(upstream.base() + "/berlin-group/v1.3/consents", HttpMethod.POST, new HttpEntity<>(body, headers), String.class);

        FakeUpstream.Call call = upstream.onlyCallTo("POST", "/berlin-group/v1.3/consents");
        assertThat(call.header("Date")).matches("[A-Z][a-z]{2}, \\d{2} [A-Z][a-z]{2} \\d{4} \\d{2}:\\d{2}:\\d{2} GMT");
        assertThat(call.header("X-Request-ID")).matches(UUID);
        assertThat(call.header("PSU-IP-Address")).isNotBlank();
        assertThat(call.header("PSU-Device-ID")).matches(UUID);
        assertThat(call.header("PSU-Device-Name")).isEqualTo("OBP-Hola");
        assertThat(call.header("Digest")).isEqualTo(BerlinGroupSigner.digest(call.body));
        assertThat(call.header("TPP-Signature-Certificate"))
                .isEqualTo(new BerlinGroupSigner(tpp.keyPair.getPrivate(), tpp.certificate).certificateHeader());
        Matcher signature = SIGNATURE.matcher(call.header("Signature"));
        assertThat(signature.matches()).as(call.header("Signature")).isTrue();
        // TPP-Nok-Redirect-URI is sent but, as NextGenPSD2 says, not signed.
        assertThat(signature.group(2)).isEqualTo("digest x-request-id tpp-redirect-uri");
        String signingString = "digest: " + call.header("Digest") + "\nx-request-id: " + call.header("X-Request-ID")
                + "\ntpp-redirect-uri: https://hola.example.com/main.html";
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(tpp.certificate.getPublicKey());
        verifier.update(signingString.getBytes(StandardCharsets.UTF_8));
        assertThat(verifier.verify(Base64.getDecoder().decode(signature.group(3)))).isTrue();
    }

    @Test
    @DisplayName("headers the caller already set are kept, and calls that are not Berlin Group are not signed")
    void callerHeadersKeptAndOtherCallsUnsigned() throws Exception {
        upstream.on("GET", "/berlin-group/v1.3/accounts", 200, "{\"accounts\":[]}");
        upstream.on("GET", "/obp/v5.1.0/banks", 200, "{\"banks\":[]}");
        RestTemplate restTemplate = signing().restTemplate();
        HttpHeaders headers = new HttpHeaders();
        headers.add("PSU-Device-Name", "Susan's phone");
        headers.add("PSU-IP-Address", "203.0.113.7");

        restTemplate.exchange(upstream.base() + "/berlin-group/v1.3/accounts", HttpMethod.GET, new HttpEntity<>(headers), String.class);
        restTemplate.getForObject(upstream.base() + "/obp/v5.1.0/banks", String.class);

        FakeUpstream.Call accounts = upstream.onlyCallTo("GET", "/berlin-group/v1.3/accounts");
        assertThat(accounts.header("PSU-Device-Name")).isEqualTo("Susan's phone");
        assertThat(accounts.header("PSU-IP-Address")).isEqualTo("203.0.113.7");
        assertThat(accounts.header("Digest")).isEqualTo(BerlinGroupSigner.digest(""));
        assertThat(accounts.header("Signature")).contains("headers=\"digest x-request-id\"");
        FakeUpstream.Call banks = upstream.onlyCallTo("GET", "/obp/v5.1.0/banks");
        assertThat(banks.header("Signature")).isNull();
        assertThat(banks.header("TPP-Signature-Certificate")).isNull();
        assertThat(banks.header("PSU-Device-ID")).isNull();
    }

    @Test
    @DisplayName("without the signing properties, Berlin Group calls are sent unsigned")
    void signingIsOffByDefault() throws Exception {
        upstream.on("GET", "/berlin-group/v1.3/accounts", 200, "{\"accounts\":[]}");

        config("", "").restTemplate().getForObject(upstream.base() + "/berlin-group/v1.3/accounts", String.class);

        FakeUpstream.Call call = upstream.onlyCallTo("GET", "/berlin-group/v1.3/accounts");
        assertThat(call.header("Signature")).isNull();
        assertThat(call.header("Digest")).isNull();
        assertThat(call.header("X-Request-ID")).matches(UUID);
    }

    @Test
    @DisplayName("a configured PSU-Device-ID is used as it is")
    void configuredDeviceIdIsUsed() throws Exception {
        upstream.on("GET", "/berlin-group/v1.3/accounts", 200, "{\"accounts\":[]}");
        RestTemplateConfig config = new RestTemplateConfig();
        RequestResponseLogger logger = new RequestResponseLogger();
        ReflectionTestUtils.setField(logger, "redisService", mock(RedisService.class));
        ReflectionTestUtils.setField(config, "requestResponseLogger", logger);
        ReflectionTestUtils.setField(config, "berlinGroupSigningKeyPath", keyFile.toString());
        ReflectionTestUtils.setField(config, "berlinGroupSigningCertificatePath", certificateFile.toString());
        ReflectionTestUtils.setField(config, "psuDeviceId", "5f0c3a52-0a7e-4c5e-9a7f-3f5d2a6b8c11");
        config.loadBerlinGroupSigner();

        config.restTemplate().getForObject(upstream.base() + "/berlin-group/v1.3/accounts", String.class);

        assertThat(upstream.onlyCallTo("GET", "/berlin-group/v1.3/accounts").header("PSU-Device-ID"))
                .isEqualTo("5f0c3a52-0a7e-4c5e-9a7f-3f5d2a6b8c11");
    }

    @Test
    @DisplayName("only one of the two signing properties, or files that cannot be read, stop startup")
    void misconfigurationStopsStartup() {
        assertThatThrownBy(() -> config(keyFile.toString(), ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("both");
        assertThatThrownBy(() -> config("", certificateFile.toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("both");
        assertThatThrownBy(() -> config(keyFile + ".missing", certificateFile.toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot read the Berlin Group signing key");
    }

    @Test
    @DisplayName("the Date header always has a two-digit day and is in GMT")
    void httpDate() {
        assertThat(RestTemplateConfig.httpDate(Instant.parse("2026-12-03T09:05:07Z"))).isEqualTo("Thu, 03 Dec 2026 09:05:07 GMT");
    }
}
