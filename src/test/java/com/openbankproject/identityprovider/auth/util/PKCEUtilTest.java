package com.openbankproject.identityprovider.auth.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PKCEUtilTest {

    @Test
    @DisplayName("the S256 challenge matches the example in RFC 7636, appendix B")
    void challengeOfTheRfcExample() {
        assertThat(PKCEUtil.generateCodeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
                .isEqualTo("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
    }

    @Test
    @DisplayName("a verifier is 86 unpadded base64url characters (64 random bytes) and differs every time")
    void verifierShape() {
        String first = PKCEUtil.generateCodeVerifier();
        String second = PKCEUtil.generateCodeVerifier();
        assertThat(first).hasSize(86).matches("[A-Za-z0-9_-]+");
        assertThat(first).isNotEqualTo(second);
    }
}
