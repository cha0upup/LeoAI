package org.leo.web.interceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.leo.core.entity.User;
import org.leo.web.security.RoleAwareAdminEndpoint;
import org.leo.web.security.PermissionService;
import org.leo.web.security.AdminOnlyEndpoint;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LoginInterceptorTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final PermissionService permissionService = mock(PermissionService.class);
    private final LoginInterceptor interceptor = new LoginInterceptor(permissionService);

    @Test
    void unauthenticatedRequestsKeepTheJsonErrorContract() throws Exception {
        var response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(requestFor(null, "/platform/fixture"), response,
                handlerFor(DefaultAdminHandler.class)));
        assertError(response, 401, Map.of("code", 401, "msg", "用户未登录"));
    }

    @Test
    void rejectsNonControllerHandlersBeforeReadingTheSession() throws Exception {
        var response = new MockHttpServletResponse();
        var request = new MockHttpServletRequest("GET", "/platform/fixture");

        assertFalse(interceptor.preHandle(request, response, new Object()));
        assertError(response, 403, Map.of("code", 403, "msg", "禁止访问"));
        verifyNoInteractions(permissionService);
    }

    @Test
    void rejectsNormalUsersInTheAdminNamespaceByDefault() throws Exception {
        HttpServletRequest request = requestFor(normalUser(), "/platform/admin/audit-logs");
        var response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(request, response, handlerFor(DefaultAdminHandler.class)));
        assertError(response, 403, Map.of("code", 403, "msg", "管理员权限不足"));
    }

    @ParameterizedTest
    @ValueSource(classes = {RoleAwareHandler.class, RoleAwareMethodHandler.class})
    void allowsAnExplicitRoleAwareEndpointToApplyItsOwnPolicy(Class<?> handlerType) throws Exception {
        User user = normalUser();

        assertTrue(interceptor.preHandle(
                requestFor(user, "/platform/admin/users"),
                mock(HttpServletResponse.class),
                handlerFor(handlerType)));
    }

    @ParameterizedTest
    @ValueSource(classes = {RoleAwareHandlerWithAdminOnlyMethod.class, AdminOnlyHandlerWithRoleAwareMethod.class})
    void explicitAdminRestrictionTakesPrecedenceAcrossAnnotationLevels(Class<?> handlerType) throws Exception {
        var response = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(requestFor(normalUser(), "/platform/admin/fixture"), response,
                handlerFor(handlerType)));
        assertError(response, 403, Map.of("code", 403, "msg", "管理员权限不足"));
    }

    @Test
    void allowsNormalUserReadingSanitizedModelCatalog() throws Exception {
        User user = normalUser();

        assertTrue(interceptor.preHandle(
                requestFor(user, "/platform/ai/models"),
                mock(HttpServletResponse.class),
                handlerFor(DefaultAdminHandler.class)));
    }

    @Test
    void rejectsNormalUserOnExplicitAdminOnlyEndpoint() throws Exception {
        User user = normalUser();

        assertFalse(interceptor.preHandle(
                requestFor(user, "/platform/disguise-manager/preview"),
                responseWithWriter(),
                handlerFor(AdminOnlyHandler.class)));
    }

    @Test
    void allowsAdminOnExplicitAdminOnlyEndpoint() throws Exception {
        User user = new User();
        user.setPrivilege("admin");

        assertTrue(interceptor.preHandle(
                requestFor(user, "/platform/disguise-manager/preview"),
                mock(HttpServletResponse.class),
                handlerFor(AdminOnlyHandler.class)));
    }

    @Test
    void restrictsRequiredPasswordChangeSessionToPasswordAndLogoutEndpoints() throws Exception {
        User user = normalUser();
        user.setPasswordChangeRequired(1);
        var blockedResponse = new MockHttpServletResponse();

        assertFalse(interceptor.preHandle(
                requestFor(user, "/platform/agents"),
                blockedResponse,
                handlerFor(DefaultAdminHandler.class)));
        assertError(blockedResponse, 403, Map.of("code", 403, "msg", "请先更新密码后继续使用",
                "data", Map.of("passwordChangeRequired", true)));

        assertTrue(interceptor.preHandle(
                requestFor(user, "/platform/user/change-password"),
                mock(HttpServletResponse.class),
                handlerFor(DefaultAdminHandler.class)));
        assertTrue(interceptor.preHandle(
                requestFor(user, "/platform/user/logout"),
                mock(HttpServletResponse.class),
                handlerFor(DefaultAdminHandler.class)));
    }

    private static User normalUser() {
        User user = new User();
        user.setPrivilege("normal");
        return user;
    }

    private static void assertError(MockHttpServletResponse response, int status, Map<String, Object> body)
            throws Exception {
        assertEquals(status, response.getStatus());
        assertEquals("application/json;charset=UTF-8", response.getContentType());
        assertEquals("UTF-8", response.getCharacterEncoding());
        assertEquals(JSON.valueToTree(body), JSON.readTree(response.getContentAsByteArray()));
    }

    private static HandlerMethod handlerFor(Class<?> type) throws NoSuchMethodException {
        Method method = type.getDeclaredMethod("handle");
        return new HandlerMethod(newInstance(type), method);
    }

    private static Object newInstance(Class<?> type) {
        try {
            return type.getDeclaredConstructor().newInstance();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private HttpServletRequest requestFor(User user, String uri) {
        HttpSession session = mock(HttpSession.class);
        when(session.getAttribute("user")).thenReturn(user);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getMethod()).thenReturn("GET");
        when(request.getContextPath()).thenReturn("");
        when(request.getRequestURI()).thenReturn(uri);
        when(request.getSession()).thenReturn(session);
        when(permissionService.getCurrentUser(request)).thenReturn(user);
        return request;
    }

    private static HttpServletResponse responseWithWriter() throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);
        when(response.getWriter()).thenReturn(new PrintWriter(new StringWriter()));
        return response;
    }

    private static class DefaultAdminHandler {
        public void handle() {
        }
    }

    @RoleAwareAdminEndpoint
    private static class RoleAwareHandler {
        public void handle() {
        }
    }

    private static class RoleAwareMethodHandler {
        @RoleAwareAdminEndpoint
        public void handle() {
        }
    }

    @AdminOnlyEndpoint
    private static class AdminOnlyHandler {
        public void handle() {
        }
    }

    @RoleAwareAdminEndpoint
    private static class RoleAwareHandlerWithAdminOnlyMethod {
        @AdminOnlyEndpoint
        public void handle() {
        }
    }

    @AdminOnlyEndpoint
    private static class AdminOnlyHandlerWithRoleAwareMethod {
        @RoleAwareAdminEndpoint
        public void handle() {
        }
    }
}
