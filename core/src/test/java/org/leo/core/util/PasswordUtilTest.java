package org.leo.core.util;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordUtilTest {

    @Test
    void hashesWithRandomSaltAndVerifiesPassword() {
        String first = PasswordUtil.hash("correct horse battery staple");
        String second = PasswordUtil.hash("correct horse battery staple");

        assertNotEquals(first, second);
        assertTrue(PasswordUtil.verify("correct horse battery staple", first));
        assertFalse(PasswordUtil.verify("wrong", first));
        assertFalse(PasswordUtil.verify("correct horse battery staple", "5f4dcc3b5aa765d61d8327deb882cf99"));
    }

    @Test
    void keepsUnpaddedStorageAndAcceptsPaddedStoredValues() {
        String password = " fixture password ";
        String stored = PasswordUtil.hash(password);
        String[] fields = stored.split("\\$", -1);

        assertEquals(4, fields.length);
        assertEquals("pbkdf2-sha256", fields[0]);
        assertEquals("210000", fields[1]);
        assertFalse(stored.contains("="));
        for (int i = 2; i < fields.length; i++) {
            fields[i] = Base64.getEncoder().encodeToString(Base64.getDecoder().decode(fields[i]));
        }
        assertTrue(PasswordUtil.verify(password, String.join("$", fields)));
        assertFalse(PasswordUtil.verify(password, stored + "$extra"));
    }

    @Test
    void rejectsUnboundedOrMalformedPbkdf2Parameters() {
        String tinySalt = "pbkdf2-sha256$210000$AA$AAAAAAAAAAAAAAAAAAAAAA";
        String excessiveWork = "pbkdf2-sha256$2147483647$AAAAAAAAAAAAAAAAAAAAAA$"
                + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

        assertFalse(PasswordUtil.verify("password", tinySalt));
        assertFalse(PasswordUtil.verify("password", excessiveWork));
    }
}
