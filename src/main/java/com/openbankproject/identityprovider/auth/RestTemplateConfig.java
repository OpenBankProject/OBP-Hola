package com.openbankproject.identityprovider.auth;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.jwk.RSAKey;
import com.openbankproject.JwsUtil;
import com.openbankproject.RequestResponseLogger;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.http.*;
import org.apache.http.client.HttpClient;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.entity.BufferedHttpEntity;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.protocol.HttpContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import javax.net.ssl.*;
import java.io.*;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.security.*;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.text.ParseException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import javax.annotation.PostConstruct;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.openbankproject.SessionUtils.getSessionId;

@Configuration
public class RestTemplateConfig {
    private static final Logger logger = LoggerFactory.getLogger(RestTemplateConfig.class);

    @Value("${mtls.keyStore.path:}")
    private Resource keyStoreResource;
    @Value("${mtls.keyStore.password:}")
    private char[] keyStorePassword;
    @Value("${mtls.keyStore.alias:}")
    private String keyStoreAlias;
    @Value("${mtls.trustStore.path:}")
    private Resource trustStoreResource;
    @Value("${mtls.trustStore.password:}")
    private char[] trustStorePassword;
    @Value("${force_jws:}")
    private String forceJws;
    /** Bounds on every outbound call, the identity providers' discovery documents included. */
    @Value("${http_client.connect_timeout_ms:5000}")
    private int connectTimeoutMillis = 5_000;
    @Value("${http_client.read_timeout_ms:30000}")
    private int readTimeoutMillis = 30_000;
    /** PEM private key and certificate Hola signs Berlin Group requests with; both empty means no signing. */
    @Value("${berlin_group.signing.private_key_path:}")
    private String berlinGroupSigningKeyPath;
    @Value("${berlin_group.signing.certificate_path:}")
    private String berlinGroupSigningCertificatePath;
    /** The PSU-Device-Name, and the PSU-Device-ID (a UUID; one derived from the name when empty), of signed requests. */
    @Value("${berlin_group.psu_device_name:OBP-Hola}")
    private String psuDeviceName = "OBP-Hola";
    @Value("${berlin_group.psu_device_id:}")
    private String psuDeviceId;

    private BerlinGroupSigner berlinGroupSigner;

    private static final DateTimeFormatter HTTP_DATE =
            DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC);

    @Autowired
    private RequestResponseLogger requestResponseLogger;

    private boolean isMtlsConfigured() {
        return keyStoreResource != null
                && StringUtils.isNotBlank(keyStoreResource.getFilename())
                && trustStoreResource != null
                && StringUtils.isNotBlank(trustStoreResource.getFilename());
    }

    @Bean
    public RestTemplate restTemplate() throws IOException, GeneralSecurityException {
        HttpClient httpClient;
        if (isMtlsConfigured()) {
            TrustManager[] trustManagers = trustManagers();
            SSLContext sslContext = sslContext(trustManagers);
            SSLConnectionSocketFactory socketFactory = new SSLConnectionSocketFactory(sslContext);
            httpClient = HttpClients.custom()
                    .setSSLSocketFactory(socketFactory)
                    .addInterceptorLast(this::requestIntercept)
                    .addInterceptorLast(this::responseIntercept)
                    .build();
        } else {
            logger.info("MTLS not configured, using plain HTTP client");
            httpClient = HttpClients.custom()
                    .addInterceptorLast(this::requestIntercept)
                    .addInterceptorLast(this::responseIntercept)
                    .build();
        }

        HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory(httpClient);
        factory.setConnectTimeout(connectTimeoutMillis);
        factory.setConnectionRequestTimeout(connectTimeoutMillis);
        factory.setReadTimeout(readTimeoutMillis);
        return new RestTemplate(factory);
    }

    private SSLContext sslContext(TrustManager[] trustManagers) throws IOException, GeneralSecurityException {
        KeyManager[] keyManagers = getKeyManagers();
        SSLContext sslContext = SSLContext.getInstance("SSL");
        sslContext.init(keyManagers, trustManagers, new SecureRandom());
        return sslContext;
    }

    private KeyManager[] getKeyManagers() throws IOException, GeneralSecurityException {
        String alg = KeyManagerFactory.getDefaultAlgorithm();
        KeyManagerFactory keyManagerFactory = KeyManagerFactory.getInstance(alg);
        KeyStore ks = KeyStore.getInstance("jks");
        try (InputStream inputStream = keyStoreResource.getInputStream()){
            ks.load(inputStream, keyStorePassword);
        }
        keyManagerFactory.init(ks, keyStorePassword);
        return keyManagerFactory.getKeyManagers();
    }

    private TrustManager[] trustManagers() throws IOException, GeneralSecurityException {
        String alg = TrustManagerFactory.getDefaultAlgorithm();
        TrustManagerFactory trustManagerFactory = TrustManagerFactory.getInstance(alg);

        KeyStore ks = KeyStore.getInstance("jks");
        try(InputStream input = trustStoreResource.getInputStream()) {
            ks.load(input, trustStorePassword);
        }
        trustManagerFactory.init(ks);
        return trustManagerFactory.getTrustManagers();
    }
    
    public String getOrEmptyValue(String name, org.apache.http.HttpResponse response) {
        if(response.getFirstHeader(name) != null) {
            return response.getFirstHeader(name).getValue();
        } else {
            return "";
        }
    }

    private void traceResponse(HttpResponse response, String body) throws IOException {
        logger.info("=========================== response begin ================================================ Session ID : {}", getSessionId());
        logger.info("=== Status Line : {}, Session ID : {}", response.getStatusLine(), getSessionId());
        logger.info("=== Headers : {}, Session ID : {}", RequestResponseLogger.redactHeaders(response.getAllHeaders()), getSessionId());
        logger.info("=== Response body: {}, Session ID : {}", RequestResponseLogger.redactBody(body), getSessionId());
        logger.info("=========================== response end =================================================== Session ID : {}", getSessionId());
        
        // Save to Redis
        requestResponseLogger.saveResponseInfoToRedis(response, body);
    }

    private void responseIntercept(org.apache.http.HttpResponse response, HttpContext httpContext) throws IOException {
        HttpRequest req = (HttpRequest)httpContext.getAttribute("http.request");
        String uri = req.getRequestLine().getUri();
        // Transform non-repeatable entity => repeatable entity.
        makeInputStreamOfEntityRepeatable(response);
        // Get HTTP body from the response
        String httpBody = "";
        try {
            httpBody = getHttpResponseBody(response.getEntity().getContent()).toString();
        } catch (IOException e) {
            e.printStackTrace();
        }
        traceResponse(response, httpBody);
        if(forceJws(uri)) {
            
            String xJwsSignature = getOrEmptyValue("x-jws-signature", response);
            String digest = getOrEmptyValue("digest", response);
            String verb = req.getRequestLine().getMethod().toLowerCase();
            
            String jwsProtectedHeaderAsString = "";
            String rebuiltDetachedPayload = "";
            String x5c = "";
            String sigT = "";
            try {
                // Extract JOSE Protected Header and certain values of it
                jwsProtectedHeaderAsString = JWSObject.parse(xJwsSignature).getHeader().toString();
                JsonNode jphNode = new ObjectMapper().readTree(jwsProtectedHeaderAsString);
                x5c = jphNode.get("x5c").toString().replace("[", "")
                        .replace("]", "").replace("\"", "");
                sigT = jphNode.get("sigT").toString().replace("[", "")
                        .replace("]", "").replace("\"", "");

                // Recreate detached payload
                String parsString = (String)jphNode.get("sigD").get("pars").toString();
                String[] pars = parsString.replace("[", "")
                        .replace("]", "").split(",");
                String name = "";
                for (String nameWithQuotes : Arrays.asList(pars)) {
                    name = nameWithQuotes.replace("\"", "");
                    if(name.equalsIgnoreCase("(status-line)")) {
                        rebuiltDetachedPayload = rebuiltDetachedPayload + name + ": " + verb + " " + uri + "\n";
                    } else {
                        rebuiltDetachedPayload = rebuiltDetachedPayload + name + ": " + response.getFirstHeader(name).getValue() + "\n";
                    }
                }
            } catch (ParseException | JsonProcessingException e) {
                e.printStackTrace();
            }
            final String BEGIN_CERT = "-----BEGIN CERTIFICATE-----";
            final String END_CERT = "-----END CERTIFICATE-----";
            String pem = BEGIN_CERT + x5c + END_CERT;
            // Verify JWS
            boolean isVerifiedJws = JwsUtil.verifyJwsSignature(sigT, httpBody, xJwsSignature, digest, pem, rebuiltDetachedPayload);
            if(!isVerifiedJws) {
                ProtocolVersion version = response.getStatusLine().getProtocolVersion();
                response.setStatusLine(version, 400, "The signed response cannot be verified.");
            }
        }
    }

    /**
     * Transform non-repeatable entity => repeatable entity.
     * Repeatable entity is the entity capable of producing its data more than once.
     * A repeatable entity's getContent() and writeTo(OutputStream) methods
     * can be called more than once whereas a non-repeatable entity's can not.
     */
    private void makeInputStreamOfEntityRepeatable(HttpResponse response) {
        final HttpEntity entity = response.getEntity();
        if (entity != null) {
            try {
                response.setEntity(new BufferedHttpEntity(entity));
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
    }

    private void traceRequest(HttpRequest request, String body) throws IOException, RestClientException {
        logger.info("=========================== request begin ================================================ Session ID : {}", getSessionId());
        logger.info("=== Request Line : {}, Session ID : {}", request.getRequestLine(), getSessionId());
        logger.info("=== Headers : {}, Session ID : {}", RequestResponseLogger.redactHeaders(request.getAllHeaders()), getSessionId());
        logger.info("=== Request body: {}, Session ID : {}", RequestResponseLogger.redactBody(body), getSessionId());
        logger.info("============================= request end ================================================ Session ID : {}", getSessionId());

        requestResponseLogger.saveRequestInfoToRedis(request, body).toString();
    }

    private void requestIntercept(org.apache.http.HttpRequest request, HttpContext httpContext) throws RestClientException, IOException {
        Header[] headers = request.getHeaders(HttpHeaders.CONTENT_TYPE);
        if(ArrayUtils.isEmpty(headers)) {
            request.setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
        }
        String url = request.getRequestLine().getUri();
        String httpBody = getHttpBody(request).toString();
        // NextGenPSD2 makes X-Request-ID (a UUID) mandatory on every Berlin Group request, signed or not.
        if (isBerlinGroupCall(url) && request.getFirstHeader("X-Request-ID") == null) {
            request.setHeader("X-Request-ID", UUID.randomUUID().toString());
        }
        if (berlinGroupSigner != null && isBerlinGroupCall(url)) {
            addBerlinGroupSignature(request, httpBody);
        } else if(forceJws(url)) {
            String httpMethod = request.getRequestLine().getMethod().toLowerCase();
            InetAddress ip = getInetAddress();
            JwsUtil jwsUtil = new JwsUtil();
            Map<String, String> requestHeaders = new HashMap<>();
            String host = request.getFirstHeader("host").getValue().replaceAll(":8080", ":8081");
            requestHeaders.put("host", host);
            requestHeaders.put("content-type", request.getFirstHeader("content-type").getValue());
            requestHeaders.put("psu-ip-address", ip.getHostAddress());
            requestHeaders.put("psu-geo-location", "GEO:52.506931,13.144558");
            String digest = jwsUtil.createDigestHeaderValue(httpBody);
            String xJwsSignature = jwsUtil.createJwsSignature((RSAKey)getRsaKey().get("jwk"), (String)getRsaKey().get("x5c"), httpMethod, url, requestHeaders, httpBody);
            // Set request's mandatory headers
            request.setHeader("host", host);
            request.setHeader("Digest", digest);
            request.setHeader("x-jws-signature", xJwsSignature);
            request.setHeader("PSU-IP-Address", ip.getHostAddress());
            request.setHeader("PSU-GEO-Location", "GEO:52.506931,13.144558");
            request.setHeader("X-Request-ID", UUID.randomUUID().toString());
            logger.debug("Digest: " + digest);
            logger.debug("X-JWS-Signature: " + xJwsSignature);
        }
        traceRequest(request, httpBody);
    }

    /** force_jws values Hola no longer has calls for: it calls OBP-API on v5.1.0, not on these versions. */
    private static final List<String> STANDARDS_WITHOUT_CALLS = Arrays.asList("OBPv4.0.0", "OBPv3.1.0");

    /** The configured force_jws standards that match none of Hola's calls, so they sign nothing. */
    static List<String> standardsMatchingNoCall(String forceJwsSetting) {
        if (forceJwsSetting == null || forceJwsSetting.trim().isEmpty()) return Collections.emptyList();
        return Arrays.stream(forceJwsSetting.split(","))
                .map(String::trim)
                .filter(s -> STANDARDS_WITHOUT_CALLS.stream().anyMatch(s::equalsIgnoreCase))
                .collect(Collectors.toList());
    }

    @PostConstruct
    void warnAboutStandardsMatchingNoCall() {
        List<String> stale = standardsMatchingNoCall(forceJws);
        if (!stale.isEmpty()) {
            logger.warn("force_jws lists " + stale + ", but Hola calls OBP-API on v5.1.0: these entries sign no request. Use OBPv5.1.0 to sign OBP-API calls.");
        }
    }

    /**
     * Reads the Berlin Group signing key and certificate when both are configured. Setting only one of
     * them, or files that cannot be read, stops startup rather than sending unsigned requests.
     */
    @PostConstruct
    void loadBerlinGroupSigner() {
        boolean keySet = StringUtils.isNotBlank(berlinGroupSigningKeyPath);
        boolean certificateSet = StringUtils.isNotBlank(berlinGroupSigningCertificatePath);
        if (keySet != certificateSet) {
            throw new IllegalStateException("Set both berlin_group.signing.private_key_path and berlin_group.signing.certificate_path, or neither");
        }
        if (!keySet) {
            logger.info("Berlin Group request signing is off: berlin_group.signing.private_key_path is not set");
            return;
        }
        try {
            berlinGroupSigner = BerlinGroupSigner.fromPemFiles(Paths.get(berlinGroupSigningKeyPath), Paths.get(berlinGroupSigningCertificatePath));
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            throw new IllegalStateException("Cannot read the Berlin Group signing key " + berlinGroupSigningKeyPath
                    + " or certificate " + berlinGroupSigningCertificatePath + ": " + e.getMessage(), e);
        }
        if (StringUtils.isBlank(psuDeviceId)) {
            psuDeviceId = UUID.nameUUIDFromBytes(("OBP-Hola " + psuDeviceName).getBytes(StandardCharsets.UTF_8)).toString();
        }
        logger.info("Berlin Group requests are signed with key " + berlinGroupSigner.keyId());
    }

    /**
     * Adds what OBP-API's Berlin Group checks require on top of the X-Request-ID already set: Date,
     * PSU-IP-Address, PSU-Device-ID and PSU-Device-Name (each kept when the caller set it), then Digest,
     * Signature and TPP-Signature-Certificate.
     */
    private void addBerlinGroupSignature(HttpRequest request, String httpBody) {
        setIfAbsent(request, "Date", httpDate(Instant.now()));
        setIfAbsent(request, "PSU-IP-Address", getInetAddress().getHostAddress());
        setIfAbsent(request, "PSU-Device-ID", psuDeviceId);
        setIfAbsent(request, "PSU-Device-Name", psuDeviceName);
        Map<String, String> signed = berlinGroupSigner.sign(httpBody, name -> {
            Header header = request.getFirstHeader(name);
            return header == null ? null : header.getValue();
        });
        signed.forEach(request::setHeader);
    }

    private static void setIfAbsent(HttpRequest request, String name, String value) {
        if (request.getFirstHeader(name) == null) {
            request.setHeader(name, value);
        }
    }

    /** An HTTP date (RFC 7231), always with a two-digit day, in GMT. */
    static String httpDate(Instant instant) {
        return HTTP_DATE.format(instant);
    }

    private boolean forceJws(String url) {
        return forcesJws(forceJws, url);
    }

    /** Whether the URL is one of OBP-API's Berlin Group v1.3 endpoints. */
    static boolean isBerlinGroupCall(String url) {
        return url != null && url.contains("/berlin-group/v1.3/");
    }

    /** Whether the force_jws setting (comma-separated standards, spaces allowed) asks for JWS on this URL. */
    static boolean forcesJws(String forceJwsSetting, String url) {
        if (forceJwsSetting == null || url == null) return false;
        String[] standards = Arrays.stream(forceJwsSetting.split(",")).map(String::trim).toArray(String[]::new);
        HashMap<String, String> pathOfStandard = new HashMap<String, String>();
        pathOfStandard.put("BGv1.3", "berlin-group/v1.3");
        pathOfStandard.put("OBPv5.1.0", "obp/v5.1.0");
        pathOfStandard.put("UKv1.3", "open-banking/v3.1");
        boolean force = false;
        for (Map.Entry<String,String> path : pathOfStandard.entrySet()) {
            for (String standard : standards) {
                if(standard.equalsIgnoreCase(path.getKey())) {
                    if(url.contains(path.getValue())) force = true;
                }
            }
        }
        return force;
    }

    /** This host's address, or the loopback address when the host name does not resolve. */
    private InetAddress getInetAddress() {
        try {
            return InetAddress.getLocalHost();
        } catch (UnknownHostException e) {
            logger.warn("Cannot resolve this host's address, using the loopback address: " + e.getMessage());
            return InetAddress.getLoopbackAddress();
        }
    }

    private StringBuilder getHttpBody(HttpRequest request) {
        StringBuilder httpBody = new StringBuilder();
        if(request instanceof HttpEntityEnclosingRequest) {
            HttpEntityEnclosingRequest enclosingRequest = ((HttpEntityEnclosingRequest) request);
            HttpEntity requestEntity = enclosingRequest.getEntity();

            try {
                InputStream inputStream =  requestEntity.getContent();
                try (Reader reader = new BufferedReader(new InputStreamReader
                        (inputStream, Charset.forName(StandardCharsets.UTF_8.name())))) {
                    int c = 0;
                    while ((c = reader.read()) != -1) {
                        httpBody.append((char) c);
                    }
                }
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        return httpBody;
    }

    public StringBuilder getHttpResponseBody(InputStream inputStream) {
        StringBuilder httpBody = new StringBuilder();
        try {
            try (Reader reader = new BufferedReader(new InputStreamReader
                    (inputStream, Charset.forName(StandardCharsets.UTF_8.name())))) {
                int c = 0;
                while ((c = reader.read()) != -1) {
                    httpBody.append((char) c);
                }
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
        return httpBody;
    }

    private HashMap<String, Object> getRsaKey() {
        KeyStore ks = null;
        String alias = keyStoreAlias;
        Key key = null;
        try {
            ks = KeyStore.getInstance("jks");
            InputStream inputStream = keyStoreResource.getInputStream();
            ks.load(inputStream, keyStorePassword);
            key = ks.getKey(alias, keyStorePassword);
        } catch (KeyStoreException | IOException | NoSuchAlgorithmException | UnrecoverableKeyException | CertificateException e) {
            e.printStackTrace();
        }
        KeyPair keyPair = null;
        RSAKey jwk = null;
        String x5cValue = "";
        if (key instanceof PrivateKey) {
            // Get certificate of public key
            X509Certificate cert = null;
            try {
                cert = (X509Certificate)ks.getCertificate(alias);
            } catch (KeyStoreException e) {
                e.printStackTrace();
            }

            // Get public key
            PublicKey publicKey = cert.getPublicKey();

            // Return a key pair
            keyPair = new KeyPair(publicKey, (PrivateKey) key);
            // Convert to JWK format
            jwk = new RSAKey.Builder(
                    (RSAPublicKey) keyPair.getPublic())
                    .privateKey(keyPair.getPrivate())
                    .build();
            try {
                Base64 encoder = new Base64(64);
                x5cValue = new String(encoder.encode(cert.getEncoded()));
            } catch (CertificateEncodingException e) {
                e.printStackTrace();
            }
        }
        HashMap<String, Object> result = new HashMap<>();
        result.put("jwk", jwk);
        result.put("x5c", x5cValue);
        return result;
    }
}