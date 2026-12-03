package org.leo.service.audit;

import org.leo.core.util.json.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 为 Web 和 AI 审计记录脱敏请求参数，不修改原始数据。 */
public final class AuditParameterSanitizer {

    private static final Logger logger = LoggerFactory.getLogger(AuditParameterSanitizer.class);
    private static final Set<String> SENSITIVE_FIELDS = Set.of(
            "password", "pwd", "passwd", "secret", "token", "key", "credential",
            "content", "data", "filedata", "base64", "access_token", "api_key");
    private static final Pattern INLINE_SECRET = Pattern.compile(
            "(?i)(^|[?&;])((?:password|passwd|pwd|token|access_token|secret|api_key)=)([^&;\\s]*)");
    private static final Pattern AUTHORITY_PASSWORD =
            Pattern.compile("(://[^:/?#\\s]+:)[^@/?#\\s]+(@)");
    private static final int MAX_DEPTH = 32;

    private AuditParameterSanitizer() {
    }

    /** 未传参数时保留空字段；JSON 序列化失败时也只记录脱敏后的内容。 */
    public static String serializeForAudit(Map<String, Object> params) {
        if (params == null) return null;
        Map<String, Object> sanitized = sanitize(params);
        try {
            return JsonUtil.toJsonString(sanitized);
        } catch (RuntimeException e) {
            logger.warn("序列化审计参数失败: {}", e.getMessage());
            return sanitized.toString();
        }
    }

    public static Map<String, Object> sanitize(Map<String, Object> params) {
        Map<String, Object> sanitized = new LinkedHashMap<>();
        if (params != null) {
            Set<Object> ancestors = Collections.newSetFromMap(new IdentityHashMap<>());
            ancestors.add(params);
            params.forEach((key, value) -> sanitized.put(key, sanitizeValue(key, value, 0, ancestors)));
        }
        return sanitized;
    }

    private static Object sanitizeValue(String fieldName, Object value, int depth, Set<Object> ancestors) {
        if (value == null) return null;
        if (fieldName != null && SENSITIVE_FIELDS.contains(fieldName.trim().toLowerCase(Locale.ROOT))) {
            return "***";
        }
        if (value instanceof String text) {
            String sanitized = INLINE_SECRET.matcher(text).replaceAll("$1$2***");
            return AUTHORITY_PASSWORD.matcher(sanitized).replaceAll("$1***$2");
        }
        if (!(value instanceof Map<?, ?>) && !(value instanceof List<?>)) return value;
        // 只跟踪当前递归路径，避免把其他分支中复用的对象误判为循环引用。
        if (depth >= MAX_DEPTH || !ancestors.add(value)) return "[truncated]";
        try {
            if (value instanceof Map<?, ?> map) {
                Map<String, Object> nested = new LinkedHashMap<>();
                map.forEach((key, item) -> {
                    String name = key == null ? "" : key.toString();
                    nested.put(name, sanitizeValue(name, item, depth + 1, ancestors));
                });
                return nested;
            }
            return ((List<?>) value).stream()
                    .map(item -> sanitizeValue(fieldName, item, depth + 1, ancestors)).toList();
        } finally {
            ancestors.remove(value);
        }
    }
}
