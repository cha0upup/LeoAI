package org.leo.service.audit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.leo.core.entity.AuditLogQuery;
import org.leo.dao.mapper.AuditLogMapper;
import org.leo.dao.mapper.AuditLogMapper.DailyCount;
import org.leo.service.audit.AuditLogService.AuditTrendDay;
import org.mockito.ArgumentCaptor;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AuditLogServiceTest {
    private final AuditLogMapper mapper = mock(AuditLogMapper.class);
    private final AuditLogService logs = new AuditLogService(mapper);

    @Test
    void readingSummaryPageDoesNotRewriteTheCallersQuery() {
        AuditLogQuery query = AuditLogQuery.page(2001, 0);
        query.setUserId(" user ");
        query.setKeyword(" search ");
        query.setStatus(" ");
        query.setStartTime(" 2026-01-01 00:00:00 ");
        when(mapper.findAuditLogListItems(any(), eq(1001))).thenReturn(List.of());

        assertEquals(0, logs.getSummaryPage(query).total());
        assertEquals(" user ", query.getUserId());
        assertEquals(" search ", query.getKeyword());
        var normalized = ArgumentCaptor.forClass(AuditLogQuery.class);
        verify(mapper).findAuditLogListItems(normalized.capture(), eq(1001));
        assertNotSame(query, normalized.getValue());
        assertEquals("user", normalized.getValue().getUserId());
        assertEquals("search", normalized.getValue().getKeyword());
        assertEquals("2026-01-01 00:00:00", normalized.getValue().getStartTime());
        assertNull(normalized.getValue().getStatus());
    }

    @ParameterizedTest
    @CsvSource({"0, 7", "1, 1", "3, 3", "120, 90"})
    void operationAndTrendStatisticsShareTheCalendarWindow(int days, int expectedDays) {
        when(mapper.countAuditLogsByDay(anyString(), anyString())).thenAnswer(call -> {
            String startTime = call.getArgument(0);
            return List.of(new DailyCount(startTime.substring(0, 10), 2L));
        });

        var today = LocalDate.of(2026, 1, 2);
        List<AuditTrendDay> trend;
        try (var clock = mockStatic(LocalDate.class, CALLS_REAL_METHODS)) {
            clock.when(LocalDate::now).thenReturn(today);
            trend = logs.getTrendStatistics(days);
            logs.getOperationStatistics(days);
        }

        assertEquals(expectedDays, trend.size());
        LocalDate start = today.minusDays(expectedDays - 1L);
        String startTime = start + " 00:00:00";
        String endTime = today.plusDays(1) + " 00:00:00";
        verify(mapper).countAuditLogsByDay(startTime, endTime);
        verify(mapper).countAuditLogsByOperationType(startTime, endTime);
        for (int i = 0; i < expectedDays; i++) {
            assertEquals(start.plusDays(i).toString(), trend.get(i).day());
            assertEquals(i == 0 ? 2 : 0, trend.get(i).count());
        }
    }

    @Test
    void omittedDaysKeepsAllOperationHistoryAndAFilledSevenDayTrend() {
        when(mapper.countAuditLogsByDay("2025-12-27 00:00:00", "2026-01-03 00:00:00"))
                .thenReturn(List.of(new DailyCount("2026-01-02", 3L)));
        var today = LocalDate.of(2026, 1, 2);
        List<AuditTrendDay> trend;
        try (var clock = mockStatic(LocalDate.class, CALLS_REAL_METHODS)) {
            clock.when(LocalDate::now).thenReturn(today);
            logs.getOperationStatistics(null);
            trend = logs.getTrendStatistics(null);
        }

        verify(mapper).countAuditLogsByOperationType(null, null);
        assertEquals(7, trend.size());
        assertEquals(new AuditTrendDay("12-27", "2025-12-27", 0), trend.get(0));
        assertEquals(new AuditTrendDay("01-02", "2026-01-02", 3), trend.get(6));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsNonPositiveRetentionWithoutDeletingLogs(int days) {
        assertThrows(IllegalArgumentException.class, () -> logs.deleteOldAuditLogs(days));
        verifyNoInteractions(mapper);
    }

    @Test
    void veryLongRetentionDoesNotDeleteLogs() {
        assertEquals(0, logs.deleteOldAuditLogs(Integer.MAX_VALUE));
        verifyNoInteractions(mapper);
    }

    @Test
    void blankFiltersRemainIneligibleForFilteredDeletion() {
        AuditLogQuery query = AuditLogQuery.page(null, null);
        query.setKeyword(" ");

        assertThrows(IllegalArgumentException.class, () -> logs.deleteAuditLogsByFilter(query));

        assertEquals(" ", query.getKeyword());
        verifyNoInteractions(mapper);
    }
}
