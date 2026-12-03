package org.leo.service.audit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.leo.core.util.json.JsonUtil;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AuditParameterSanitizerTest {

    @Test
    void redactsNestedParametersWithoutChangingTheCallersData() {
        var sensitiveFields = List.of("password", "pwd", "passwd", "secret", "token", "key", "credential",
                "content", "data", "filedata", "base64", "access_token", "api_key", " PASSWORD ");
        Map<String, Object> connection = new LinkedHashMap<>();
        sensitiveFields.forEach(field -> connection.put(field, "fixture-secret"));
        connection.put("port", 3306);
        connection.put("enabled", true);
        connection.put("optional", null);
        Map<String, Object> source = Map.of("connections", List.of(connection, connection));

        Map<String, Object> sanitized = AuditParameterSanitizer.sanitize(source);
        Map<?, ?> nested = (Map<?, ?>) ((List<?>) sanitized.get("connections")).get(0);
        assertEquals(nested, ((List<?>) sanitized.get("connections")).get(1));
        sensitiveFields.forEach(field -> assertEquals("***", nested.get(field), field));
        assertEquals(3306, nested.get("port"));
        assertEquals(true, nested.get("enabled"));
        assertTrue(nested.containsKey("optional"));
        assertNull(nested.get("optional"));
        assertEquals("fixture-secret", connection.get("password"));
    }

    @Test
    void redactsInlineCredentialsAndPreservesUsefulUrlFields() {
        String url = "jdbc:mysql://alice:authority-secret@localhost/db?password=query-secret&port=3306;api_key=key-secret";
        assertEquals("jdbc:mysql://alice:***@localhost/db?password=***&port=3306;api_key=***",
                AuditParameterSanitizer.sanitize(Map.of("url", url)).get("url"));
        assertEquals("token=***", AuditParameterSanitizer.sanitize(Map.of("value", "token=secret")).get("value"));
    }

    @Test
    void keepsNestedKeyConversionAndInsertionOrder() {
        Map<Object, Object> fields = new LinkedHashMap<>();
        fields.put(17, "ordinary value");
        fields.put(null, "unnamed value");
        fields.put(" Password ", "fixture-secret");

        var result = (Map<?, ?>) AuditParameterSanitizer.sanitize(Map.of("fields", fields)).get("fields");

        assertEquals(List.of("17", "", " Password "), List.copyOf(result.keySet()));
        assertEquals(List.of("ordinary value", "unnamed value", "***"), List.copyOf(result.values()));
    }

    @Test
    void handlesNullFieldsAndCyclicParameters() {
        assertTrue(AuditParameterSanitizer.sanitize(null).isEmpty());
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("password", null);
        params.put(null, "ordinary value");
        params.put("self", params);
        params.put("again", params);
        List<Object> list = new ArrayList<>();
        list.add("ordinary value");
        list.add(list);
        params.put("list", list);
        Map<String, Object> sanitized = AuditParameterSanitizer.sanitize(params);
        assertNull(sanitized.get("password"));
        assertEquals("ordinary value", sanitized.get(null));
        assertEquals("[truncated]", sanitized.get("self"));
        assertEquals("[truncated]", sanitized.get("again"));
        assertEquals(List.of("ordinary value", "[truncated]"), sanitized.get("list"));
        assertTrue(JsonUtil.toJsonString(sanitized).contains("[truncated]"));
    }

    @Test
    @ResourceLock("java.util.Locale.default")
    void redactionDoesNotDependOnTheServerLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            assertEquals("***", AuditParameterSanitizer.sanitize(Map.of("FILEDATA", "sensitive")).get("FILEDATA"));
        } finally {
            Locale.setDefault(previous);
        }
    }
}
