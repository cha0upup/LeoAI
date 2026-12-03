package org.leo.service.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.leo.dao.mapper.SystemConfigMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class SystemConfigServiceTest {

    private final SystemConfigMapper mapper = mock(SystemConfigMapper.class);
    private final SystemConfigService service = new SystemConfigService(mapper);

    @Test
    void trimsTheLookupKeyAndStoredText() {
        when(mapper.findValueByKey("key")).thenReturn(" fixture value ");

        assertEquals("fixture value", service.getString(" key ", "fallback"));
        verify(mapper).findValueByKey("key");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "\t\u3000 ")
    void returnsTheUnchangedDefaultForMissingOrBlankStoredText(String stored) {
        when(mapper.findValueByKey("key")).thenReturn(stored);
        assertEquals(" fallback ", service.getString("key", " fallback "));
    }

    @ParameterizedTest
    @CsvSource({"10, 10", "0, 6", "100, 64"})
    void boundsParsedIntegers(int value, int expected) {
        when(mapper.findValueByKey("key")).thenReturn("  " + value + "  ");
        assertEquals(expected, service.getInt(" key ", 8, 6, 64));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "invalid")
    void usesDefaultForMissingOrMalformedConfiguration(String value) {
        when(mapper.findValueByKey("key")).thenReturn(value);
        assertEquals(8, service.getInt("key", 8, 6, 64));
    }

    @Test
    void usesDefaultWhenStoreIsUnavailable() {
        when(mapper.findValueByKey("key")).thenThrow(new IllegalStateException("offline"));
        assertEquals(8, service.getInt("key", 8, 6, 64));
    }

    @Test
    void rejectsInvalidBoundsBeforeReadingConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> service.getInt("key", 8, 9, 6));
        assertThrows(IllegalArgumentException.class, () -> service.getInt("key", 5, 6, 64));
        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t\u3000 "})
    void blankKeysDoNotReachTheDatabase(String key) {
        assertEquals("fallback", service.getString(key, "fallback"));
        assertEquals(8, service.getInt(key, 8, 6, 64));
        assertEquals("配置键不能为空",
                assertThrows(IllegalArgumentException.class, () -> service.setString(key, "value", null)).getMessage());
        verifyNoInteractions(mapper);
    }

    @ParameterizedTest
    @CsvSource({"' fixture value ', 'fixture value'", ", ''", "' ', ''"})
    void writesNormalizedTextWithTheOriginalDescription(String value, String expected) {
        when(mapper.upsert("key", expected, "string", " description ")).thenReturn(1);

        service.setString(" key ", value, " description ");

        verify(mapper).upsert("key", expected, "string", " description ");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2})
    void rejectsWritesThatDoNotAffectExactlyOneRow(int changed) {
        when(mapper.upsert("key", "value", "string", null)).thenReturn(changed);

        assertEquals("配置写入失败",
                assertThrows(IllegalStateException.class, () -> service.setString("key", "value", null)).getMessage());
    }
}
