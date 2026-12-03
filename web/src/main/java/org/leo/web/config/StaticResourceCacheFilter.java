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
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String method = request.getMethod();
        return !"GET".equalsIgnoreCase(method) && !"HEAD".equalsIgnoreCase(method);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        applyCacheHeaders(requestPath(request), response);
        filterChain.doFilter(request, response);
    }

    private static void applyCacheHeaders(String requestPath, HttpServletResponse response) {
        if (requestPath.startsWith("/assets/")) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, HASHED_ASSET_CACHE_CONTROL);
        } else if (isSpaEntryRequest(requestPath)) {
            response.setHeader(HttpHeaders.CACHE_CONTROL, HTML_CACHE_CONTROL);
            response.setHeader(HttpHeaders.PRAGMA, "no-cache");
            response.setDateHeader(HttpHeaders.EXPIRES, 0L);
        }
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
        // 只用最后一段判断文件扩展名，路由的上级路径可以带点。
        return requestPath.indexOf('.', requestPath.lastIndexOf('/') + 1) < 0;
    }
}
