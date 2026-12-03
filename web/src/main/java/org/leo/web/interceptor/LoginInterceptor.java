package org.leo.web.interceptor;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.leo.core.entity.User;
import org.leo.core.security.AccessPolicy;
import org.leo.core.util.ApiResponse;
import org.leo.web.security.AdminOnlyEndpoint;
import org.leo.web.security.PermissionService;
import org.leo.web.security.RoleAwareAdminEndpoint;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.util.Map;

/** 登录与权限拦截器；适用路径和公开入口由 WebConfig 统一维护。 */
@Component
public class LoginInterceptor implements HandlerInterceptor {
    private static final Logger logger = LoggerFactory.getLogger(LoginInterceptor.class);
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private final PermissionService permissionService;

    public LoginInterceptor(PermissionService permissionService) {
        this.permissionService = permissionService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
            return true;
        }

        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return reject(response, HttpServletResponse.SC_FORBIDDEN, "禁止访问");
        }

        User user = permissionService.getCurrentUser(request);
        if (user == null) {
            return reject(response, HttpServletResponse.SC_UNAUTHORIZED, "用户未登录");
        }

        String requestPath = request.getRequestURI().substring(request.getContextPath().length());
        if (user.requiresPasswordChange() && !isPasswordChangePath(requestPath)) {
            return reject(response, HttpServletResponse.SC_FORBIDDEN, "请先更新密码后继续使用",
                    Map.of("passwordChangeRequired", true));
        }

        if (requiresAdmin(handlerMethod, requestPath) && !AccessPolicy.isAdmin(user)) {
            return reject(response, HttpServletResponse.SC_FORBIDDEN, "管理员权限不足");
        }

        return true;
    }

    private static boolean requiresAdmin(HandlerMethod handler, String requestPath) {
        // 显式管理员限制优先于控制器自行处理角色的声明。
        if (hasEndpointAnnotation(handler, AdminOnlyEndpoint.class)) {
            return true;
        }
        return requestPath.startsWith("/platform/admin/")
                && !hasEndpointAnnotation(handler, RoleAwareAdminEndpoint.class);
    }

    private static boolean hasEndpointAnnotation(HandlerMethod handler, Class<? extends Annotation> annotation) {
        return handler.hasMethodAnnotation(annotation) || handler.getBeanType().isAnnotationPresent(annotation);
    }

    private boolean isPasswordChangePath(String requestPath) {
        return "/platform/user/change-password".equals(requestPath)
                || "/platform/user/logout".equals(requestPath);
    }

    private static boolean reject(HttpServletResponse response, int status, String message) {
        return reject(response, status, message, null);
    }

    private static boolean reject(HttpServletResponse response, int status, String message, Map<String, Object> data) {
        var body = ApiResponse.error(status, message);
        if (data != null) body.put("data", data);
        response.setStatus(status);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        try {
            OBJECT_MAPPER.writeValue(response.getWriter(), body);
        } catch (IOException e) {
            logger.error("写入登录拦截器错误响应失败", e);
        }
        return false;
    }
}
