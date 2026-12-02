package com.openbankproject.testsupport;

import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Date;

/**
 * Self-signed RSA certificates and the JKS stores Hola reads them from (mtls.keyStore / mtls.trustStore),
 * made fresh for each test run so no key material lives in the repository.
 */
public final class TestCertificates {

    public static final char[] PASSWORD = "test-store-password".toCharArray();

    public final KeyPair keyPair;
    public final X509Certificate certificate;

    private TestCertificates(KeyPair keyPair, X509Certificate certificate) {
        this.keyPair = keyPair;
        this.certificate = certificate;
    }

    /** A 2048-bit RSA key with a certificate for CN=commonName, valid for localhost and 127.0.0.1. */
    public static TestCertificates selfSigned(String commonName) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair keyPair = generator.generateKeyPair();
            X500Name name = new X500Name("CN=" + commonName);
            long now = System.currentTimeMillis();
            JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(name, BigInteger.valueOf(now),
                    new Date(now - 60_000), new Date(now + 86_400_000L), name, keyPair.getPublic());
            builder.addExtension(Extension.subjectAlternativeName, false, new GeneralNames(new GeneralName[]{
                    new GeneralName(GeneralName.dNSName, "localhost"),
                    new GeneralName(GeneralName.iPAddress, "127.0.0.1")}));
            X509Certificate certificate = new JcaX509CertificateConverter().getCertificate(
                    builder.build(new JcaContentSignerBuilder("SHA256withRSA").build(keyPair.getPrivate())));
            return new TestCertificates(keyPair, certificate);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The certificate as the x5c value of a JWS header: base64 DER, no line breaks. */
    public String x5c() {
        try {
            return Base64.getEncoder().encodeToString(certificate.getEncoded());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A JKS key store holding this key and certificate under the alias. */
    public KeyStore keyStore(String alias) {
        try {
            KeyStore store = KeyStore.getInstance("jks");
            store.load(null, null);
            store.setKeyEntry(alias, keyPair.getPrivate(), PASSWORD, new Certificate[]{certificate});
            return store;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A JKS trust store holding the certificates. */
    public static KeyStore trustStore(TestCertificates... trusted) {
        try {
            KeyStore store = KeyStore.getInstance("jks");
            store.load(null, null);
            for (int i = 0; i < trusted.length; i++) {
                store.setCertificateEntry("trusted-" + i, trusted[i].certificate);
            }
            return store;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Writes the store to a file in the directory and returns its path. */
    public static Path write(KeyStore store, Path directory, String fileName) {
        try {
            Path file = directory.resolve(fileName);
            try (OutputStream out = Files.newOutputStream(file)) {
                store.store(out, PASSWORD);
            }
            return file;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
