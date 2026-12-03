package org.leo.web.exception;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ApiExceptionTest {

    @Test
    void keepsAnImmutableSnapshotOfDetailsIncludingNullValues() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("previousValue", null);
        source.put("revision", 7);
        var details = ApiException.conflict("已变化", source).getDetails();
        source.clear();

        assertEquals(List.of("previousValue", "revision"), new ArrayList<>(details.keySet()));
        assertNull(details.get("previousValue"));
        assertEquals(7, details.get("revision"));
        assertThrows(UnsupportedOperationException.class, () -> details.put("revision", 8));
    }

    @Test
    void treatsMissingAndEmptyDetailsAsEmpty() {
        assertEquals(Map.of(), ApiException.conflict("已变化").getDetails());
        assertEquals(Map.of(), ApiException.conflict("已变化", null).getDetails());
        assertEquals(Map.of(), ApiException.conflict("已变化", Map.of()).getDetails());
    }
}
