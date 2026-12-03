package org.leo.service.user;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.leo.core.entity.User;
import org.leo.dao.mapper.UserMapper;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UserServiceTest {
    private static final String PREVIOUS_UPDATE_TIME = "2026-01-01 00:00:00";

    private final UserMapper mapper = mock(UserMapper.class);
    private final UserService users = new UserService(mapper);

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "\t\u3000 ")
    void skipsStorageForBlankLookupKeys(String value) {
        assertNull(users.getUserById(value));
        assertNull(users.getUserByName(value));
        assertFalse(users.isUserNameTaken(value));
        assertEquals(List.of(), users.getUsersByTeamId(value));
        verifyNoInteractions(mapper);
    }

    @Test
    void trimsLookupKeysWithoutChangingCaseAndKeepsAccountDefaults() {
        User member = snapshot("Account-A");
        member.setPrivilege("legacy");
        User leader = snapshot("Account-B");
        leader.setPrivilege("leader");
        leader.setPasswordChangeRequired(1);
        when(mapper.findUserById("Account-A")).thenReturn(member);
        when(mapper.findUserByUsername("Example-Name")).thenReturn(leader);
        when(mapper.existsUserByUsername("Example-Name")).thenReturn(true);
        when(mapper.findUsersByTeamId("Team-A")).thenReturn(List.of(member, leader));

        assertSame(member, users.getUserById(" Account-A "));
        assertSame(leader, users.getUserByName(" Example-Name "));
        assertTrue(users.isUserNameTaken(" Example-Name "));
        assertEquals(List.of(member, leader), users.getUsersByTeamId(" Team-A "));
        assertEquals("normal", member.getPrivilege());
        assertEquals(0, member.getPasswordChangeRequired());
        assertEquals("leader", leader.getPrivilege());
        assertEquals(1, leader.getPasswordChangeRequired());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "\t\u3000 ")
    void rejectsBlankTeamAndLoginIdsBeforeWriting(String id) {
        assertEquals("teamId不能为空",
                assertThrows(IllegalArgumentException.class, () -> users.detachTeamMembers(id)).getMessage());
        assertEquals("userId不能为空",
                assertThrows(IllegalArgumentException.class, () -> users.recordSuccessfulLogin(id, "fixture-hash")).getMessage());
        verifyNoInteractions(mapper);
    }

    @Test
    void trimsTeamAndLoginIdsWithoutChangingCase() {
        User user = snapshot("Account-A");
        when(mapper.recordSuccessfulLogin(eq("Account-A"), eq("fixture-hash"), anyString())).thenReturn(user);

        users.detachTeamMembers(" Team-A ");
        assertSame(user, users.recordSuccessfulLogin(" Account-A ", "fixture-hash"));

        verify(mapper).detachTeamMembers(eq("Team-A"), anyString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void updatesTheSnapshotOnlyAfterTheMapperAcceptsTheWrite(boolean written) {
        User user = snapshot("account");
        when(mapper.updateUserById(same(user), anyString())).thenAnswer(call -> {
            User submitted = call.getArgument(0);
            assertEquals(7, submitted.getAccountRevision());
            assertEquals(PREVIOUS_UPDATE_TIME, submitted.getUpdateTime());
            return written;
        });

        assertEquals(written, users.updateUser(user));

        ArgumentCaptor<String> timestamp = ArgumentCaptor.forClass(String.class);
        verify(mapper).updateUserById(same(user), timestamp.capture());
        assertEquals(written ? 8 : 7, user.getAccountRevision());
        assertEquals(written ? timestamp.getValue() : PREVIOUS_UPDATE_TIME, user.getUpdateTime());
    }

    @Test
    void deletesOnlyTheVersionInThePreviouslyReadSnapshot() {
        when(mapper.deleteUser(" account ", 7)).thenReturn(true);

        assertTrue(users.deleteUser(snapshot(" account ")));
        verify(mapper).deleteUser(" account ", 7);
    }

    @ParameterizedTest
    @MethodSource("invalidSnapshots")
    void rejectsMissingIdsBeforeCallingTheMapper(User user) {
        assertEquals("userId不能为空",
                assertThrows(IllegalArgumentException.class, () -> users.updateUser(user)).getMessage());
        assertEquals("userId不能为空",
                assertThrows(IllegalArgumentException.class, () -> users.deleteUser(user)).getMessage());
        verifyNoInteractions(mapper);
    }

    private static Stream<User> invalidSnapshots() {
        return Stream.of(null, snapshot(null), snapshot(""), snapshot("\t\u3000 "));
    }

    private static User snapshot(String userId) {
        User user = new User();
        user.setUserId(userId);
        user.setAccountRevision(7);
        user.setUpdateTime(PREVIOUS_UPDATE_TIME);
        return user;
    }
}
