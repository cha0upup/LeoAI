package org.leo.web.interceptor;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.leo.web.exception.ApiException;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** 启动期间允许加载静态页面，API 要等应用就绪后才处理。 */
@Component
public class BootstrapReadinessInterceptor implements HandlerInterceptor {
    private static final int RETRY_AFTER_SECONDS = 2;
    private final ApplicationAvailability availability;

    public BootstrapReadinessInterceptor(ApplicationAvailability availability) {
        this.availability = availability;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if ("OPTIONS".equalsIgnoreCase(request.getMethod())) return true;
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        if (availability.getReadinessState() == ReadinessState.ACCEPTING_TRAFFIC) return true;

        response.setIntHeader(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS);
        throw ApiException.serviceUnavailable("系统正在准备或停止服务，请稍后重试");
    }
}
