package com.openbankproject.identityprovider.auth;

import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.openssl.PEMKeyPair;
import org.bouncycastle.openssl.PEMParser;
import org.bouncycastle.openssl.jcajce.JcaPEMKeyConverter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Signs Berlin Group requests the way NextGenPSD2 (Implementation Guidelines 1.3.12, section 12.2) asks:
 * a Digest of the body, a Signature over digest, x-request-id and, when the request sends them, psu-id,
 * psu-corporate-id and tpp-redirect-uri, and the TPP's certificate in TPP-Signature-Certificate.
 * The Date header is sent but not signed, as the guidelines say.
 */
public final class BerlinGroupSigner {

    /** Headers the guidelines sign only when the request sends them, in the order they are signed. */
    static final List<String> CONDITIONALLY_SIGNED_HEADERS = Arrays.asList("PSU-ID", "PSU-Corporate-ID", "TPP-Redirect-URI");

    private final PrivateKey privateKey;
    private final String algorithm;
    private final String jcaAlgorithm;
    private final String keyId;
    private final String certificateHeader;

    public BerlinGroupSigner(PrivateKey privateKey, X509Certificate certificate) {
        this.privateKey = privateKey;
        String keyType = privateKey.getAlgorithm().toUpperCase(Locale.ROOT);
        if ("RSA".equals(keyType)) {
            this.algorithm = "rsa-sha256";
            this.jcaAlgorithm = "SHA256withRSA";
        } else if ("EC".equals(keyType)) {
            this.algorithm = "ecdsa-sha256";
            this.jcaAlgorithm = "SHA256withECDSA";
        } else {
            throw new IllegalArgumentException("A Berlin Group signing key must be RSA or EC, not " + privateKey.getAlgorithm());
        }
        this.keyId = "SN=" + certificate.getSerialNumber().toString(16).toUpperCase(Locale.ROOT)
                + ",CA=" + certificate.getIssuerX500Principal().getName();
        this.certificateHeader = Base64.getEncoder().encodeToString(pem(certificate).getBytes(StandardCharsets.US_ASCII));
    }

    /** A signer for the PEM private key (PKCS#8 or PKCS#1) and PEM certificate in these files. */
    public static BerlinGroupSigner fromPemFiles(Path privateKeyFile, Path certificateFile) throws IOException, GeneralSecurityException {
        String keyPem = new String(Files.readAllBytes(privateKeyFile), StandardCharsets.US_ASCII);
        byte[] certificateBytes = Files.readAllBytes(certificateFile);
        X509Certificate certificate = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(certificateBytes));
        return new BerlinGroupSigner(readPrivateKey(keyPem), certificate);
    }

    static PrivateKey readPrivateKey(String pem) throws IOException {
        try (PEMParser parser = new PEMParser(new StringReader(pem))) {
            Object parsed = parser.readObject();
            JcaPEMKeyConverter converter = new JcaPEMKeyConverter();
            if (parsed instanceof PrivateKeyInfo) {
                return converter.getPrivateKey((PrivateKeyInfo) parsed);
            }
            if (parsed instanceof PEMKeyPair) {
                return converter.getKeyPair((PEMKeyPair) parsed).getPrivate();
            }
            throw new IOException("The file does not hold an unencrypted PEM private key");
        }
    }

    /** The value of the Signature header's keyId: the certificate's serial number in hexadecimal and its issuer. */
    public String keyId() {
        return keyId;
    }

    /** The value of the TPP-Signature-Certificate header: the certificate's PEM, base64 encoded. */
    public String certificateHeader() {
        return certificateHeader;
    }

    /** The Digest header for this body: SHA-256 of its UTF-8 bytes, base64 encoded. */
    public static String digest(String body) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8));
            return "SHA-256=" + Base64.getEncoder().encodeToString(hash);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The Digest, Signature and TPP-Signature-Certificate headers for a request with this body.
     * requestHeader gives the value the request already has for a header name, or null; the request
     * must already have its X-Request-ID.
     */
    public Map<String, String> sign(String body, Function<String, String> requestHeader) {
        String digest = digest(body);
        String requestId = requestHeader.apply("X-Request-ID");
        if (requestId == null) {
            throw new IllegalStateException("A Berlin Group request needs an X-Request-ID before it is signed");
        }
        List<String> names = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        names.add("digest");
        lines.add("digest: " + digest);
        names.add("x-request-id");
        lines.add("x-request-id: " + requestId);
        for (String header : CONDITIONALLY_SIGNED_HEADERS) {
            String value = requestHeader.apply(header);
            if (value != null) {
                String name = header.toLowerCase(Locale.ROOT);
                names.add(name);
                lines.add(name + ": " + value);
            }
        }
        String signature = signatureOf(String.join("\n", lines));
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Digest", digest);
        headers.put("Signature", "keyId=\"" + keyId + "\",algorithm=\"" + algorithm + "\",headers=\""
                + String.join(" ", names) + "\",signature=\"" + signature + "\"");
        headers.put("TPP-Signature-Certificate", certificateHeader);
        return headers;
    }

    private String signatureOf(String signingString) {
        try {
            Signature signer = Signature.getInstance(jcaAlgorithm);
            signer.initSign(privateKey);
            signer.update(signingString.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signer.sign());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not sign the Berlin Group request", e);
        }
    }

    private static String pem(X509Certificate certificate) {
        try {
            String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(certificate.getEncoded());
            return "-----BEGIN CERTIFICATE-----\n" + body + "\n-----END CERTIFICATE-----\n";
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
