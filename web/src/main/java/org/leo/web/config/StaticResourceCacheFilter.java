package org.leo.web.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 页面入口保持最新，带内容哈希的构建资源可长期缓存。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class StaticResourceCacheFilter extends OncePerRequestFilter {

    static final String HTML_CACHE_CONTROL = "no-cache, no-store, must-revalidate";
    static final String HASHED_ASSET_CACHE_CONTROL = "public, max-age=31536000, immutable";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (isCacheableRequest(request)) {
            applyCacheHeaders(requestPath(request), response);
        }
        filterChain.doFilter(request, response);
    }

    private static void applyCacheHeaders(String requestPath, HttpServletResponse response) {
        if (requestPath.startsWith("/assets/")) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, HASHED_ASSET_CACHE_CONTROL);
            return;
        }
        if (!isSpaEntryRequest(requestPath)) return;
        response.setHeader(HttpHeaders.CACHE_CONTROL, HTML_CACHE_CONTROL);
        response.setHeader(HttpHeaders.PRAGMA, "no-cache");
        response.setDateHeader(HttpHeaders.EXPIRES, 0L);
    }

    private static boolean isCacheableRequest(HttpServletRequest request) {
        return "GET".equalsIgnoreCase(request.getMethod())
                || "HEAD".equalsIgnoreCase(request.getMethod());
    }

    private static String requestPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        return contextPath == null || contextPath.isEmpty() ? uri : uri.substring(contextPath.length());
    }

    private static boolean isSpaEntryRequest(String requestPath) {
        if ("/index.html".equals(requestPath)) {
            return true;
        }
        if (requestPath.startsWith("/platform/") || requestPath.startsWith("/agent-node/")) {
            return false;
        }
        return requestPath.indexOf('.', requestPath.lastIndexOf('/') + 1) < 0;
    }
}
