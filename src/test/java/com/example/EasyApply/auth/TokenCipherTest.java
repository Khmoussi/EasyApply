package com.example.EasyApply.auth;

import org.junit.jupiter.api.Test;

import java.security.SecureRandom;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class TokenCipherTest {

    private final TokenCipher cipher = new TokenCipher("a long passphrase used only in this unit test!");

    @Test
    void roundTripsWithARandomIv() {
        String stored = cipher.encrypt("ya29.secret-token");

        assertThat(stored).startsWith("v1:").doesNotContain("secret");
        assertThat(cipher.decrypt(stored)).isEqualTo("ya29.secret-token");
        assertThat(cipher.encrypt("same")).isNotEqualTo(cipher.encrypt("same"));
    }

    @Test
    void wrongKeysTamperingAndLegacyValuesDecryptToNull() {
        String stored = cipher.encrypt("ya29.secret-token");
        assertThat(new TokenCipher("another passphrase that is also long enough").decrypt(stored)).isNull();

        byte[] raw = Base64.getDecoder().decode(stored.substring(3));
        raw[raw.length - 1] ^= 1;
        assertThat(cipher.decrypt("v1:" + Base64.getEncoder().encodeToString(raw))).isNull();

        assertThat(cipher.decrypt("plain-old-token")).isNull();
        assertThat(cipher.decrypt("v1:not base64!")).isNull();
        assertThat(cipher.decrypt(null)).isNull();
        assertThat(cipher.encrypt(null)).isNull();
    }

    @Test
    void acceptsABase64Key() {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        TokenCipher withKey = new TokenCipher(Base64.getEncoder().encodeToString(key));
        assertThat(withKey.decrypt(withKey.encrypt("refresh-token"))).isEqualTo("refresh-token");
    }
}
