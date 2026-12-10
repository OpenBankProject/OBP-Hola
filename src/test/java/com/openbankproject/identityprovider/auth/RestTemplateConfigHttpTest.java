package com.openbankproject.identityprovider.auth;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.openbankproject.JwsUtil;
import com.openbankproject.RedisService;
import com.openbankproject.RequestResponseLogger;
import com.openbankproject.testsupport.FakeUpstream;
import com.openbankproject.testsupport.TestCertificates;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsParameters;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManagerFactory;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.cert.X509Certificate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * The application's own HTTP client, driven against real local servers: the headers every outbound
 * call gets, the call log it writes, force_jws request signing and response verification, mutual TLS
 * with the configured key and trust stores, and the timeouts.
 */
class RestTemplateConfigHttpTest {

    private static final String ALIAS = "hola";
    private static TestCertificates holaCertificate;
    private static TestCertificates serverCertificate;
    private static TestCertificates strangerCertificate;
    private static Path stores;

    private RedisService redisService;
    private FakeUpstream upstream;

    @BeforeAll
    static void certificates() throws Exception {
        holaCertificate = TestCertificates.selfSigned("hola-client");
        serverCertificate = TestCertificates.selfSigned("localhost");
        strangerCertificate = TestCertificates.selfSigned("stranger");
        Path target = Paths.get("target");
        Files.createDirectories(target);
        stores = Files.createTempDirectory(target, "test-stores");
    }

    @BeforeEach
    void setUp() {
        redisService = mock(RedisService.class);
        upstream = FakeUpstream.start();
    }

    @AfterEach
    void tearDown() {
        upstream.close();
    }

    private RestTemplateConfig config() {
        RestTemplateConfig config = new RestTemplateConfig();
        RequestResponseLogger logger = new RequestResponseLogger();
        ReflectionTestUtils.setField(logger, "redisService", redisService);
        ReflectionTestUtils.setField(config, "requestResponseLogger", logger);
        return config;
    }

    private static void keyStore(RestTemplateConfig config, TestCertificates certificate) {
        Path file = TestCertificates.write(certificate.keyStore(ALIAS), stores, "key-" + certificate.certificate.getSerialNumber() + ".jks");
        ReflectionTestUtils.setField(config, "keyStoreResource", new FileSystemResource(file.toFile()));
        ReflectionTestUtils.setField(config, "keyStorePassword", TestCertificates.PASSWORD);
        ReflectionTestUtils.setField(config, "keyStoreAlias", ALIAS);
    }

    private static void trustStore(RestTemplateConfig config, TestCertificates trusted) {
        Path file = TestCertificates.write(TestCertificates.trustStore(trusted), stores, "trust-" + trusted.certificate.getSerialNumber() + ".jks");
        ReflectionTestUtils.setField(config, "trustStoreResource", new FileSystemResource(file.toFile()));
        ReflectionTestUtils.setField(config, "trustStorePassword", TestCertificates.PASSWORD);
    }

    // ------------------------------------------------------------------------------ every call

    @Test
    @DisplayName("a call without a content type is sent as JSON, and only Berlin Group calls get an X-Request-ID")
    void defaultHeaders() throws Exception {
        upstream.on("GET", "/obp/v5.1.0/banks", 200, "{\"banks\":[]}");
        upstream.on("GET", "/berlin-group/v1.3/accounts", 200, "{\"accounts\":[]}");
        RestTemplate restTemplate = config().restTemplate();

        restTemplate.getForObject(upstream.base() + "/obp/v5.1.0/banks", String.class);
        FakeUpstream.Call obp = upstream.onlyCallTo("GET", "/obp/v5.1.0/banks");
        assertThat(obp.header("Content-Type")).isEqualTo(MediaType.APPLICATION_JSON_VALUE);
        assertThat(obp.header("X-Request-ID")).isNull();

        restTemplate.getForObject(upstream.base() + "/berlin-group/v1.3/accounts", String.class);
        assertThat(upstream.onlyCallTo("GET", "/berlin-group/v1.3/accounts").header("X-Request-ID"))
                .matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

        upstream.clearCalls();
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-Request-ID", "chosen-by-the-caller");
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        restTemplate.exchange(upstream.base() + "/berlin-group/v1.3/accounts", HttpMethod.GET, new HttpEntity<>(headers), String.class);
        FakeUpstream.Call kept = upstream.onlyCallTo("GET", "/berlin-group/v1.3/accounts");
        assertThat(kept.header("X-Request-ID")).isEqualTo("chosen-by-the-caller");
        assertThat(kept.header("Content-Type")).isEqualTo(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
    }

    @Test
    @DisplayName("the application log never holds Hola's client secret, its token or the tokens it is given")
    void applicationLogIsRedacted() throws Exception {
        Logger log = (Logger) LoggerFactory.getLogger(RestTemplateConfig.class);
        ch.qos.logback.classic.Level level = log.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        log.addAppender(appender);
        log.setLevel(ch.qos.logback.classic.Level.TRACE);
        try {
            upstream.on("POST", "/idp/token", 200,
                    "{\"access_token\":\"issued-token\",\"refresh_token\":\"issued-refresh\",\"id_token\":\"issued-id\"}");
            HttpHeaders headers = new HttpHeaders();
            headers.setBasicAuth("hola-client", "basic-secret");
            headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
            config().restTemplate().postForObject(upstream.base() + "/idp/token",
                    new HttpEntity<>("grant_type=client_credentials&client_secret=the-secret&client_assertion=signed-assertion", headers),
                    String.class);
            HttpHeaders bearer = new HttpHeaders();
            bearer.setBearerAuth("hola-client-token");
            upstream.on("GET", "/obp/v5.1.0/banks", 200, "{\"banks\":[]}");
            config().restTemplate().exchange(upstream.base() + "/obp/v5.1.0/banks", HttpMethod.GET,
                    new HttpEntity<>(bearer), String.class);
        } finally {
            log.detachAppender(appender);
            log.setLevel(level);
        }

        String logged = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertThat(logged).contains("POST /idp/token", "GET /obp/v5.1.0/banks", "client_secret=[REDACTED]",
                "Authorization: Basic [REDACTED]", "Authorization: Bearer [REDACTED]");
        assertThat(logged).doesNotContain("the-secret", "signed-assertion", "basic-secret",
                "aG9sYS1jbGllbnQ6YmFzaWMtc2VjcmV0", "hola-client-token", "issued-token", "issued-refresh", "issued-id");
    }

    @Test
    @DisplayName("each call and its answer are logged for the page, with Hola's token and the issued tokens redacted")
    void callLog() throws Exception {
        upstream.on("POST", "/idp/token", 200, "{\"access_token\":\"issued-token\",\"token_type\":\"Bearer\"}");
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth("hola-client-token");
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        String answer = config().restTemplate().postForObject(upstream.base() + "/idp/token",
                new HttpEntity<>("grant_type=client_credentials&client_secret=the-secret", headers), String.class);

        assertThat(answer).contains("issued-token");
        assertThat(upstream.onlyCallTo("POST", "/idp/token").body).isEqualTo("grant_type=client_credentials&client_secret=the-secret");
        ArgumentCaptor<String> entries = ArgumentCaptor.forClass(String.class);
        verify(redisService, atLeast(2)).saveLogToRedis(anyString(), entries.capture());
        String log = String.join("\n", entries.getAllValues());
        assertThat(log).contains("POST /idp/token", "grant_type=client_credentials", "client_secret=[REDACTED]",
                "Authorization: Bearer [REDACTED]", "\"access_token\":\"[REDACTED]\"", "200 OK");
        assertThat(log).doesNotContain("hola-client-token", "the-secret", "issued-token");
    }

    @Test
    @DisplayName("a server that accepts the connection and never answers is given up on after the read timeout")
    void readTimeout() throws Exception {
        RestTemplateConfig config = config();
        ReflectionTestUtils.setField(config, "readTimeoutMillis", 300);
        try (ServerSocket silent = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            RestTemplate restTemplate = config.restTemplate();
            long start = System.nanoTime();
            assertThatThrownBy(() -> restTemplate.getForObject("http://127.0.0.1:" + silent.getLocalPort() + "/", String.class))
                    .isInstanceOf(ResourceAccessException.class)
                    .hasRootCauseInstanceOf(SocketTimeoutException.class);
            assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(10_000);
        }
    }

    // -------------------------------------------------------------------------------- force_jws

    @Test
    @DisplayName("with force_jws a Berlin Group request is signed over its headers and body with the key store's key")
    void requestIsSigned() throws Exception {
        RestTemplateConfig config = config();
        keyStore(config, holaCertificate);
        ReflectionTestUtils.setField(config, "forceJws", "BGv1.3");
        upstream.on("POST", "/berlin-group/v1.3/consents", call -> signedReply(serverCertificate,
                "post /berlin-group/v1.3/consents", "{\"consentId\":\"c-1\"}", "{\"consentId\":\"c-1\"}"));
        String body = "{\"recurringIndicator\":true}";

        config.restTemplate().postForObject(upstream.base() + "/berlin-group/v1.3/consents",
                new HttpEntity<>(body, jsonHeaders()), String.class);

        FakeUpstream.Call call = upstream.onlyCallTo("POST", "/berlin-group/v1.3/consents");
        assertThat(call.header("Digest")).isEqualTo(JwsUtil.createDigestHeaderValue(body));
        assertThat(call.header("PSU-GEO-Location")).isEqualTo("GEO:52.506931,13.144558");
        assertThat(call.header("PSU-IP-Address")).isNotBlank();
        assertThat(call.header("X-Request-ID")).isNotBlank();
        String jws = call.header("x-jws-signature");
        JWSObject parsed = JWSObject.parse(jws);
        // The key store's certificate, base64 in 64-character lines as Hola encodes it.
        assertThat(parsed.getHeader().getX509CertChain().get(0).toString().replaceAll("\\s", ""))
                .isEqualTo(holaCertificate.x5c());
        String payload = "(request-target): post /berlin-group/v1.3/consents\n"
                + "host: " + call.header("host") + "\n"
                + "content-type: " + call.header("content-type") + "\n"
                + "psu-ip-address: " + call.header("PSU-IP-Address") + "\n"
                + "psu-geo-location: GEO:52.506931,13.144558\n"
                + "digest: " + call.header("Digest") + "\n";
        assertThat(JwsUtil.verifyJwsSignature((String) parsed.getHeader().getCustomParam("sigT"), body, jws,
                call.header("Digest"), pem(holaCertificate), payload)).isTrue();
    }

    @Test
    @DisplayName("with force_jws a correctly signed response is accepted, and a tampered or unsigned one is refused")
    void responseIsVerified() throws Exception {
        RestTemplateConfig config = config();
        keyStore(config, holaCertificate);
        ReflectionTestUtils.setField(config, "forceJws", "OBPv5.1.0");
        RestTemplate restTemplate = config.restTemplate();
        String path = "/obp/v5.1.0/banks";
        String body = "{\"banks\":[]}";

        upstream.on("GET", path, call -> signedReply(serverCertificate, "get " + path, body, body));
        ResponseEntity<String> accepted = restTemplate.getForEntity(upstream.base() + path, String.class);
        assertThat(accepted.getStatusCodeValue()).isEqualTo(200);
        assertThat(accepted.getBody()).isEqualTo(body);

        upstream.on("GET", path, call -> signedReply(serverCertificate, "get " + path, "{\"banks\":[\"x\"]}", body));
        assertThatThrownBy(() -> restTemplate.getForEntity(upstream.base() + path, String.class))
                .isInstanceOf(HttpClientErrorException.BadRequest.class)
                .hasMessageContaining("The signed response cannot be verified.");

        upstream.on("GET", path, call -> signedReply(serverCertificate, "get /obp/v5.1.0/other", body, body));
        assertThatThrownBy(() -> restTemplate.getForEntity(upstream.base() + path, String.class))
                .isInstanceOf(HttpClientErrorException.BadRequest.class);

        // No signature at all: refused like a bad one, not an exception from inside the HTTP client.
        upstream.on("GET", path, 200, body);
        assertThatThrownBy(() -> restTemplate.getForEntity(upstream.base() + path, String.class))
                .isInstanceOf(HttpClientErrorException.BadRequest.class)
                .hasMessageContaining("The signed response cannot be verified.");
    }

    @Test
    @DisplayName("force_jws signs only the standards it names")
    void otherStandardsAreNotSigned() throws Exception {
        RestTemplateConfig config = config();
        keyStore(config, holaCertificate);
        ReflectionTestUtils.setField(config, "forceJws", "BGv1.3");
        upstream.on("GET", "/obp/v5.1.0/banks", 200, "{}");
        config.restTemplate().getForObject(upstream.base() + "/obp/v5.1.0/banks", String.class);
        FakeUpstream.Call call = upstream.onlyCallTo("GET", "/obp/v5.1.0/banks");
        assertThat(call.header("x-jws-signature")).isNull();
        assertThat(call.header("Digest")).isNull();
    }

    // ------------------------------------------------------------------------------------- mTLS

    @Test
    @DisplayName("with key and trust stores Hola presents its client certificate and trusts only the configured server")
    void mutualTls() throws Exception {
        AtomicReference<String> clientSubject = new AtomicReference<>();
        HttpsServer server = httpsServer(serverCertificate, holaCertificate, clientSubject);
        try {
            String url = "https://localhost:" + server.getAddress().getPort() + "/obp/v5.1.0/my/mtls/certificate/current";

            RestTemplateConfig config = config();
            keyStore(config, holaCertificate);
            trustStore(config, serverCertificate);
            assertThat(config.restTemplate().getForObject(url, String.class)).isEqualTo("{\"ok\":true}");
            assertThat(clientSubject.get()).isEqualTo("CN=hola-client");

            RestTemplateConfig unknownClient = config();
            keyStore(unknownClient, strangerCertificate);
            trustStore(unknownClient, serverCertificate);
            assertThatThrownBy(() -> unknownClient.restTemplate().getForObject(url, String.class))
                    .isInstanceOf(ResourceAccessException.class);

            RestTemplateConfig untrustedServer = config();
            keyStore(untrustedServer, holaCertificate);
            trustStore(untrustedServer, strangerCertificate);
            assertThatThrownBy(() -> untrustedServer.restTemplate().getForObject(url, String.class))
                    .isInstanceOf(ResourceAccessException.class);

            assertThatThrownBy(() -> config().restTemplate().getForObject(url, String.class))
                    .as("without mTLS configured the JVM's default trust does not know the server")
                    .isInstanceOf(ResourceAccessException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("a key store without a trust store, or the reverse, leaves mTLS off")
    void mtlsNeedsBothStores() throws Exception {
        RestTemplateConfig keyOnly = config();
        keyStore(keyOnly, holaCertificate);
        assertThat((Boolean) ReflectionTestUtils.invokeMethod(keyOnly, "isMtlsConfigured")).isFalse();

        RestTemplateConfig trustOnly = config();
        trustStore(trustOnly, serverCertificate);
        assertThat((Boolean) ReflectionTestUtils.invokeMethod(trustOnly, "isMtlsConfigured")).isFalse();

        RestTemplateConfig both = config();
        keyStore(both, holaCertificate);
        trustStore(both, serverCertificate);
        assertThat((Boolean) ReflectionTestUtils.invokeMethod(both, "isMtlsConfigured")).isTrue();
        assertThat((Boolean) ReflectionTestUtils.invokeMethod(config(), "isMtlsConfigured")).isFalse();
    }

    // ---------------------------------------------------------------------------------- helpers

    private static HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private static String pem(TestCertificates certificate) {
        return "-----BEGIN CERTIFICATE-----" + certificate.x5c() + "-----END CERTIFICATE-----";
    }

    /** A response signed the way OBP-API signs one: detached JWS over the status line and the digest. */
    private static FakeUpstream.Reply signedReply(TestCertificates signer, String statusLine, String sentBody,
                                                  String signedBody) {
        try {
            String digest = JwsUtil.createDigestHeaderValue(signedBody);
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                    .type(JOSEObjectType.JOSE)
                    .base64URLEncodePayload(false)
                    .x509CertChain(java.util.Collections.singletonList(new com.nimbusds.jose.util.Base64(signer.x5c())))
                    .criticalParams(new HashSet<>(Arrays.asList("b64", "sigT", "sigD")))
                    .customParam("sigT", ZonedDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ISO_ZONED_DATE_TIME))
                    .customParam("sigD", JSONObjectUtils.parse(
                            "{\"pars\":[\"(status-line)\",\"digest\"],\"mId\":\"http://uri.etsi.org/19182/HttpHeaders\"}"))
                    .build();
            JWSObject jws = new JWSObject(header, new Payload("(status-line): " + statusLine + "\ndigest: " + digest + "\n"));
            jws.sign(new RSASSASigner(signer.keyPair.getPrivate()));
            return new FakeUpstream.Reply(200, sentBody)
                    .header("x-jws-signature", jws.serialize(true))
                    .header("digest", JwsUtil.createDigestHeaderValue(sentBody.equals(signedBody) ? sentBody : signedBody));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** An HTTPS server presenting its certificate and requiring a client certificate it trusts. */
    private static HttpsServer httpsServer(TestCertificates server, TestCertificates trustedClient,
                                           AtomicReference<String> clientSubject) throws Exception {
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(server.keyStore("server"), TestCertificates.PASSWORD);
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(TestCertificates.trustStore(trustedClient));
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), trust.getTrustManagers(), null);

        HttpsServer https = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        https.setHttpsConfigurator(new HttpsConfigurator(context) {
            @Override
            public void configure(HttpsParameters params) {
                SSLParameters parameters = context.getDefaultSSLParameters();
                parameters.setNeedClientAuth(true);
                params.setSSLParameters(parameters);
            }
        });
        https.createContext("/", exchange -> {
            X509Certificate peer = (X509Certificate) ((HttpsExchange) exchange).getSSLSession().getPeerCertificates()[0];
            clientSubject.set(peer.getSubjectX500Principal().getName());
            byte[] bytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        https.start();
        return https;
    }
}
