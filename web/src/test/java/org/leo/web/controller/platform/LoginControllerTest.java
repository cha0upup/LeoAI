package org.leo.web.controller.platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.leo.core.entity.User;
import org.leo.core.entity.Team;
import org.leo.core.util.PasswordUtil;
import org.leo.service.team.TeamService;
import org.leo.service.user.UserService;
import org.leo.web.controller.platform.LoginController.ChangePasswordRequest;
import org.leo.web.controller.platform.LoginController.LoginRequest;
import org.leo.web.controller.platform.LoginController.UpdateProfileRequest;
import org.leo.web.exception.ApiException;
import org.leo.web.security.PermissionService;
import org.leo.web.security.LoginAttemptService;
import org.leo.service.user.PasswordPolicy;
import org.leo.service.user.SystemInitializationService;
import org.leo.web.util.ControllerUtil;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

class LoginControllerTest {

    private final UserService userService = mock(UserService.class);
    private final TeamService teamService = mock(TeamService.class);
    private final PermissionService permissionService = mock(PermissionService.class);
    private final LoginAttemptService loginAttemptService = mock(LoginAttemptService.class);
    private final PasswordPolicy passwordPolicy = mock(PasswordPolicy.class);
    private final SystemInitializationService initialization = mock(SystemInitializationService.class);
    private final LoginController controller = new LoginController(
            userService, teamService, permissionService, loginAttemptService, passwordPolicy, initialization);

    @Test
    void statusKeepsItsPublicFieldsAndBooleanPasswordChangeFlag() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        when(initialization.isInitializationRequired()).thenReturn(true);
        when(passwordPolicy.getMinimumLength()).thenReturn(12);
        assertEquals(Map.of("isLoggedIn", false, "initializationRequired", true,
                "passwordMinLength", 12, "passwordMaxLength", 256), controller.status(request).get("data"));
        User user = new User("user-1", "alice", "stored-hash", "normal", "2026-09-01");
        user.setPasswordChangeRequired(1);
        when(permissionService.getCurrentUser(request)).thenReturn(user);

        Map<?, ?> data = (Map<?, ?>) controller.status(request).get("data");

        assertEquals(Set.of("isLoggedIn", "initializationRequired", "passwordMinLength", "passwordMaxLength",
                "userId", "userName", "privilege", "teamId", "passwordChangeRequired"), data.keySet());
        assertEquals(true, data.get("isLoggedIn"));
        assertEquals(false, data.get("initializationRequired"));
        assertEquals(true, data.get("passwordChangeRequired"));
        assertFalse(data.containsKey("password"));
        assertEquals("stored-hash", user.getPassword());
        verify(initialization).isInitializationRequired();
    }

    @Test
    void profileUsesTheSharedPublicViewWithTeamNameAndAccountRevision() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        User user = new User("user-1", "alice", "stored-hash", "normal", "2026-09-01");
        user.setTeamId("team-1");
        user.setAccountRevision(5L);
        Team team = new Team();
        team.setTeamName("Example team");
        when(permissionService.requireLogin(request)).thenReturn(user);
        when(teamService.getTeamById("team-1")).thenReturn(team);

        Map<?, ?> data = (Map<?, ?>) controller.profile(request).get("data");

        assertEquals(Set.of("userId", "userName", "privilege", "email", "phone", "status", "teamId",
                "teamName", "remark", "lastLoginTime", "loginCount", "createTime", "updateTime", "accountRevision"),
                data.keySet());
        assertEquals("Example team", data.get("teamName"));
        assertEquals(5L, data.get("accountRevision"));
        assertEquals("stored-hash", user.getPassword());
        verifyNoInteractions(userService);
    }

    @Test
    void rejectsAnOverlongLoginPasswordBeforeLookingUpTheAccount() {
        var request = new MockHttpServletRequest();
        var input = new LoginRequest("alice", "x".repeat(PasswordPolicy.MAX_LENGTH + 1));

        ApiException error = assertThrows(ApiException.class, () -> controller.login(request, input));

        assertEquals(400, error.getCode());
        assertEquals("用户名或密码长度超出限制", error.getMessage());
        verifyNoInteractions(userService, loginAttemptService);
    }

    @ParameterizedTest
    @ValueSource(ints = {100, 101})
    void checksTheUsernameLengthAfterTrimming(int length) {
        var request = new MockHttpServletRequest();
        String name = "x".repeat(length);
        var input = new LoginRequest(" " + name + " ", "fixture-password");

        var error = assertThrows(ApiException.class, () -> controller.login(request, input));

        if (length == 100) {
            assertEquals(401, error.getCode());
            verify(userService).getUserByName(name);
        } else {
            assertEquals(400, error.getCode());
            assertEquals("用户名或密码长度超出限制", error.getMessage());
            verifyNoInteractions(userService, loginAttemptService);
        }
    }

    @Test
    void recordsLoginAndRotatesSessionOnSuccessfulLogin() {
        User user = new User();
        user.setUserId("user-1");
        user.setUserName("alice");
        user.setPassword(PasswordUtil.hash("secret"));
        user.setStatus(1);
        when(userService.getUserByName("alice")).thenReturn(user);
        when(userService.recordSuccessfulLogin("user-1", user.getPassword())).thenReturn(user);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession(true);
        String previousSessionId = request.getSession().getId();

        var response = controller.login(request, new LoginRequest("alice", "secret"));

        assertEquals(200, response.get("code"));
        assertSame(user, request.getSession(false).getAttribute("user"));
        assertSame(user, ControllerUtil.getCurrentUser(request));
        verify(userService).recordSuccessfulLogin("user-1", user.getPassword());
        verify(loginAttemptService).recordSuccess("alice", "127.0.0.1");
        // MockHttpServletRequest supports session rotation just like the servlet container.
        assertFalse(previousSessionId.equals(request.getSession(false).getId()));
        @SuppressWarnings("unchecked")
        var data = (java.util.Map<String, Object>) response.get("data");
        assertEquals(false, data.get("passwordChangeRequired"));
    }

    @Test
    void rejectsCredentialChangesBetweenVerificationAndLoginCompletion() {
        User authenticated = new User();
        authenticated.setUserId("user-1");
        authenticated.setStatus(1);
        authenticated.setPassword(PasswordUtil.hash("secret"));
        User changed = new User();
        changed.setUserId("user-1");
        changed.setStatus(1);
        changed.setPassword(PasswordUtil.hash("replacement"));
        when(userService.getUserByName("alice")).thenReturn(authenticated);
        when(userService.recordSuccessfulLogin("user-1", authenticated.getPassword())).thenReturn(changed);
        MockHttpServletRequest request = new MockHttpServletRequest();

        ApiException error = assertThrows(ApiException.class,
                () -> controller.login(request, new LoginRequest("alice", "secret")));

        assertEquals(401, error.getCode());
        assertNull(request.getSession(false));
        verify(loginAttemptService, org.mockito.Mockito.never()).recordSuccess("alice", "127.0.0.1");
    }

    @Test
    void clearsRequiredPasswordChangeAfterSuccessfulUpdate() {
        User sessionUser = new User();
        sessionUser.setUserId("admin");
        User storedUser = new User();
        storedUser.setUserId("admin");
        storedUser.setPassword(PasswordUtil.hash("54ikun"));
        storedUser.setPasswordChangeRequired(1);
        when(permissionService.requireLogin(org.mockito.ArgumentMatchers.any())).thenReturn(sessionUser);
        when(userService.getUserById("admin")).thenReturn(storedUser);
        when(userService.updateUser(storedUser)).thenReturn(true);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession(true).setAttribute("user", sessionUser);
        String previousSessionId = request.getSession(false).getId();

        var response = controller.changePassword(request,
                new ChangePasswordRequest("54ikun", "new-password"));

        assertEquals(200, response.get("code"));
        assertEquals(0, storedUser.getPasswordChangeRequired());
        assertFalse(previousSessionId.equals(request.getSession(false).getId()));
        assertSame(storedUser, request.getSession(false).getAttribute("user"));
        assertSame(storedUser, ControllerUtil.getCurrentUser(request));
        assertTrue(PasswordUtil.verify("new-password", storedUser.getPassword()));
        verify(passwordPolicy).validate("new-password");
        verify(userService).updateUser(storedUser);
    }

    @Test
    void returnsUnauthorizedForInvalidCredentials() {
        when(userService.getUserByName("missing")).thenReturn(null);

        ApiException error = assertThrows(ApiException.class,
                () -> controller.login(new MockHttpServletRequest(),
                        new LoginRequest("missing", "wrong")));

        assertEquals(401, error.getCode());
        verify(loginAttemptService).recordFailure("missing", "127.0.0.1");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {0, 2})
    void rejectsAccountsWithoutAnEnabledStatusEvenWhenPasswordIsCorrect(Integer status) {
        User user = new User();
        user.setUserId("disabled-user");
        user.setUserName("disabled");
        user.setPassword(PasswordUtil.hash("secret"));
        user.setStatus(status);
        when(userService.getUserByName("disabled")).thenReturn(user);

        var request = new MockHttpServletRequest();
        ApiException error = assertThrows(ApiException.class,
                () -> controller.login(request, new LoginRequest("disabled", "secret")));

        assertEquals(403, error.getCode());
        assertNull(request.getSession(false));
        verify(loginAttemptService).recordFailure("disabled", "127.0.0.1");
    }

    @Test
    void reportsConflictIfTheVerifiedAccountChangedBeforeTheProfileWrite() {
        var request = new MockHttpServletRequest();
        var verified = new User();
        verified.setUserId("user-1");
        when(permissionService.requireLogin(request)).thenReturn(verified);

        ApiException error = assertThrows(ApiException.class,
                () -> controller.updateProfile(request, new UpdateProfileRequest(
                        null, null, "notes", verified.getAccountRevision())));

        assertEquals(409, error.getCode());
        assertNull(verified.getRemark());
    }
}
