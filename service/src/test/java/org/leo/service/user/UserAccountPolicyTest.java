package org.leo.service.user;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.leo.core.entity.User;

import static org.junit.jupiter.api.Assertions.*;

class UserAccountPolicyTest {

    @ParameterizedTest
    @CsvSource({"admin, admin", "leader, leader", "normal, normal", "invalid, normal", "ADMIN, normal", ", normal"})
    void normalizesRolesWithoutPromotingUnknownValues(String input, String expected) {
        assertEquals(expected, UserAccountPolicy.normalizePrivilege(input));
    }

    @Test
    void usesOnlyCanonicalStatusValuesAndKeepsOmissionDefaults() {
        assertEquals(0, UserAccountPolicy.normalizeStatus(0, 1));
        assertEquals(1, UserAccountPolicy.normalizeStatus(1, 0));
        assertThrows(IllegalArgumentException.class, () -> UserAccountPolicy.normalizeStatus(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> UserAccountPolicy.normalizeStatus(2, 0));
        assertEquals(0, UserAccountPolicy.normalizeStatus(null, 0));
        assertEquals(1, UserAccountPolicy.normalizeStatus(null, null));
    }

    @Test
    void readingAnAccountDoesNotDefaultItsStatusToEnabled() {
        assertFalse(UserAccountPolicy.isEnabled(null));
        User user = new User();
        assertFalse(UserAccountPolicy.isEnabled(user));
        user.setStatus(1);
        assertTrue(UserAccountPolicy.isEnabled(user));
    }

    @Test
    void protectsTheBuiltInAccountByIdOrName() {
        User user = new User();
        assertFalse(UserAccountPolicy.isBuiltInAdmin(user));
        assertFalse(UserAccountPolicy.isBuiltInAdmin(null));
        user.setUserId("admin");
        assertTrue(UserAccountPolicy.isBuiltInAdmin(user));
        user.setUserId("another-id");
        user.setUserName("admin");
        assertTrue(UserAccountPolicy.isBuiltInAdmin(user));
        user.setUserName("alice");
        user.setPrivilege("admin");
        assertFalse(UserAccountPolicy.isBuiltInAdmin(user));
    }
}
