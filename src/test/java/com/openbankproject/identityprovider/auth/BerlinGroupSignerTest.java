package com.openbankproject.identityprovider.auth;

import com.openbankproject.testsupport.TestCertificates;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Berlin Group request signing as NextGenPSD2 1.3.12, section 12.2 describes it, and as OBP-API checks it. */
class BerlinGroupSignerTest {

    private static final Pattern SIGNATURE = Pattern.compile(
            "keyId=\"([^\"]*)\",algorithm=\"([^\"]*)\",headers=\"([^\"]*)\",signature=\"([^\"]*)\"");

    private static TestCertificates rsa;
    private static Path files;

    @BeforeAll
    static void setUp() throws IOException {
        rsa = TestCertificates.selfSigned("hola-tpp");
        Path target = Paths.get("target");
        Files.createDirectories(target);
        files = Files.createTempDirectory(target, "bg-signing");
    }

    private static Matcher parse(String signatureHeader) {
        Matcher matcher = SIGNATURE.matcher(signatureHeader);
        assertThat(matcher.matches()).as(signatureHeader).isTrue();
        return matcher;
    }

    private static boolean verifies(String jcaAlgorithm, PublicKey key, String signingString, String signature) throws Exception {
        Signature verifier = Signature.getInstance(jcaAlgorithm);
        verifier.initVerify(key);
        verifier.update(signingString.getBytes(StandardCharsets.UTF_8));
        return verifier.verify(Base64.getDecoder().decode(signature));
    }

    @Test
    @DisplayName("the Digest is SHA-256 of the body, and an empty body has the digest of no bytes")
    void digestOfTheBody() {
        assertThat(BerlinGroupSigner.digest("")).isEqualTo("SHA-256=47DEQpj8HBSa+/TImW+5JCeuQeRkm5NMpJWZG3hSuFU=");
        assertThat(BerlinGroupSigner.digest("{}")).isEqualTo("SHA-256=RBNvo1WzZ4oRRq0W9+hknpT7T8If536DEMBg9hyq/4o=");
    }

    @Test
    @DisplayName("a request without PSU-ID or TPP-Redirect-URI signs digest and x-request-id, and the signature verifies")
    void signsDigestAndRequestId() throws Exception {
        BerlinGroupSigner signer = new BerlinGroupSigner(rsa.keyPair.getPrivate(), rsa.certificate);
        Map<String, String> request = new HashMap<>();
        request.put("X-Request-ID", "8c1f1b4e-2d5e-4a43-9d7b-2a0c3c1e6f10");

        Map<String, String> headers = signer.sign("{\"access\":{}}", request::get);

        assertThat(headers).containsOnlyKeys("Digest", "Signature", "TPP-Signature-Certificate");
        assertThat(headers.get("Digest")).isEqualTo(BerlinGroupSigner.digest("{\"access\":{}}"));
        Matcher signature = parse(headers.get("Signature"));
        // keyId: the serial number in hexadecimal and the issuer's distinguished name.
        assertThat(signature.group(1)).isEqualTo("SN=" + rsa.certificate.getSerialNumber().toString(16).toUpperCase()
                + ",CA=" + rsa.certificate.getIssuerX500Principal().getName());
        assertThat(signature.group(1)).isEqualTo(signer.keyId());
        assertThat(signature.group(2)).isEqualTo("rsa-sha256");
        assertThat(signature.group(3)).isEqualTo("digest x-request-id");
        String signingString = "digest: " + headers.get("Digest") + "\nx-request-id: 8c1f1b4e-2d5e-4a43-9d7b-2a0c3c1e6f10";
        assertThat(verifies("SHA256withRSA", rsa.certificate.getPublicKey(), signingString, signature.group(4))).isTrue();
    }

    @Test
    @DisplayName("PSU-ID, PSU-Corporate-ID and TPP-Redirect-URI are signed when the request sends them, in that order")
    void signsConditionalHeadersOnlyWhenSent() throws Exception {
        BerlinGroupSigner signer = new BerlinGroupSigner(rsa.keyPair.getPrivate(), rsa.certificate);
        Map<String, String> request = new HashMap<>();
        request.put("X-Request-ID", "id-1");
        request.put("TPP-Redirect-URI", "https://hola.example.com/main.html");
        request.put("PSU-ID", "susan");

        Map<String, String> headers = signer.sign("", request::get);

        Matcher signature = parse(headers.get("Signature"));
        assertThat(signature.group(3)).isEqualTo("digest x-request-id psu-id tpp-redirect-uri");
        String signingString = "digest: " + BerlinGroupSigner.digest("") + "\nx-request-id: id-1\npsu-id: susan"
                + "\ntpp-redirect-uri: https://hola.example.com/main.html";
        assertThat(verifies("SHA256withRSA", rsa.certificate.getPublicKey(), signingString, signature.group(4))).isTrue();
    }

    @Test
    @DisplayName("TPP-Signature-Certificate is the certificate's PEM, base64 encoded")
    void certificateHeaderIsBase64OfThePem() throws Exception {
        BerlinGroupSigner signer = new BerlinGroupSigner(rsa.keyPair.getPrivate(), rsa.certificate);

        String pem = new String(Base64.getDecoder().decode(signer.certificateHeader()), StandardCharsets.US_ASCII);

        assertThat(pem).startsWith("-----BEGIN CERTIFICATE-----\n").endsWith("-----END CERTIFICATE-----\n");
        X509Certificate decoded = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
        assertThat(decoded).isEqualTo(rsa.certificate);
    }

    @Test
    @DisplayName("a request without an X-Request-ID is not signed")
    void refusesARequestWithoutRequestId() {
        BerlinGroupSigner signer = new BerlinGroupSigner(rsa.keyPair.getPrivate(), rsa.certificate);

        assertThatThrownBy(() -> signer.sign("", name -> null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("X-Request-ID");
    }

    @Test
    @DisplayName("an EC key signs with ecdsa-sha256, and a key that is neither RSA nor EC is refused")
    void keyTypes() throws Exception {
        KeyPairGenerator ecGenerator = KeyPairGenerator.getInstance("EC");
        ecGenerator.initialize(256);
        KeyPair ec = ecGenerator.generateKeyPair();
        X500Name name = new X500Name("CN=hola-ec");
        long now = System.currentTimeMillis();
        X509Certificate ecCertificate = new JcaX509CertificateConverter().getCertificate(
                new JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now), new Date(now - 60_000), new Date(now + 86_400_000L),
                        name, ec.getPublic()).build(new JcaContentSignerBuilder("SHA256withECDSA").build(ec.getPrivate())));
        Map<String, String> request = new HashMap<>();
        request.put("X-Request-ID", "id-ec");

        Matcher signature = parse(new BerlinGroupSigner(ec.getPrivate(), ecCertificate).sign("", request::get).get("Signature"));

        assertThat(signature.group(2)).isEqualTo("ecdsa-sha256");
        String signingString = "digest: " + BerlinGroupSigner.digest("") + "\nx-request-id: id-ec";
        assertThat(verifies("SHA256withECDSA", ec.getPublic(), signingString, signature.group(4))).isTrue();

        KeyPairGenerator dsaGenerator = KeyPairGenerator.getInstance("DSA");
        dsaGenerator.initialize(2048);
        KeyPair dsa = dsaGenerator.generateKeyPair();
        assertThatThrownBy(() -> new BerlinGroupSigner(dsa.getPrivate(), rsa.certificate))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("RSA or EC");
    }

    @Test
    @DisplayName("PEM files with a PKCS#8 or a PKCS#1 key are read, and a file that holds no key is refused")
    void readsPemFiles() throws Exception {
        Path certificate = files.resolve("tpp.pem");
        Files.write(certificate, pem(rsa.certificate).getBytes(StandardCharsets.US_ASCII));
        Path pkcs8 = files.resolve("tpp-key-pkcs8.pem");
        Files.write(pkcs8, ("-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(rsa.keyPair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n").getBytes(StandardCharsets.US_ASCII));
        Path pkcs1 = files.resolve("tpp-key-pkcs1.pem");
        Files.write(pkcs1, pem(rsa.keyPair).getBytes(StandardCharsets.US_ASCII));

        assertThat(BerlinGroupSigner.fromPemFiles(pkcs8, certificate).keyId())
                .startsWith("SN=" + rsa.certificate.getSerialNumber().toString(16).toUpperCase());
        assertThat(pem(rsa.keyPair)).startsWith("-----BEGIN RSA PRIVATE KEY-----");
        assertThat(BerlinGroupSigner.fromPemFiles(pkcs1, certificate).certificateHeader())
                .isEqualTo(new BerlinGroupSigner(rsa.keyPair.getPrivate(), rsa.certificate).certificateHeader());
        assertThatThrownBy(() -> BerlinGroupSigner.fromPemFiles(certificate, certificate))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("private key");
    }

    private static String pem(Object object) throws IOException {
        StringWriter out = new StringWriter();
        try (JcaPEMWriter writer = new JcaPEMWriter(out)) {
            writer.writeObject(object);
        }
        return out.toString();
    }
}
