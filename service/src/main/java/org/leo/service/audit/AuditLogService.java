package org.leo.service.audit;

import org.leo.core.entity.AuditLog;
import org.leo.core.entity.AuditLogCounts;
import org.leo.core.entity.AuditLogListItem;
import org.leo.core.entity.AuditLogQuery;
import org.leo.dao.mapper.AuditLogMapper;
import org.leo.dao.mapper.AuditLogMapper.DailyCount;
import org.leo.dao.mapper.AuditLogMapper.SubjectStatistics;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;

/**
 * 审计日志服务类
 * 
 * @author LeoSpring
 * @version 2.1
 */
@Service
public class AuditLogService {
    private final AuditLogMapper auditLogMapper;
    private static final DateTimeFormatter DATE_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DAY_KEY_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DAY_LABEL_FORMAT = DateTimeFormatter.ofPattern("MM-dd");
    private static final int RECENT_DAYS = 7;
    private static final int MAX_STATISTICS_DAYS = 90;

    public AuditLogService(AuditLogMapper auditLogMapper) {
        this.auditLogMapper = auditLogMapper;
    }

    /**
     * 插入审计日志
     */
    public boolean insertAuditLog(AuditLog auditLog) {
        if (auditLog == null) {
            return false;
        }
        if (!hasText(auditLog.getLogId())) {
            auditLog.setLogId(UUID.randomUUID().toString());
        }
        if (!hasText(auditLog.getCreateTime())) {
            auditLog.setCreateTime(DATE_TIME_FORMAT.format(LocalDateTime.now()));
        }
        if (!hasText(auditLog.getStatus())) {
            auditLog.setStatus("SUCCESS");
        }
        return auditLogMapper.insertAuditLog(auditLog);
    }

    /**
     * 根据ID查询审计日志
     */
    public AuditLog findAuditLogById(String logId) {
        if (!hasText(logId)) {
            return null;
        }
        return auditLogMapper.findAuditLogById(logId);
    }

    /** 同一次读取中返回分页和筛选后的全量计数，避免并发写入让两者使用不同快照。 */
    @Transactional(readOnly = true)
    public AuditLogSummaryPage getSummaryPage(AuditLogQuery query) {
        AuditLogQuery normalized = normalizeQuery(query);
        int limit = normalized.getLimit();
        int offset = normalized.getOffset();
        boolean firstPage = offset == 0;
        // 首页多读一条摘要，区分恰好一页和仍有下一页。
        int rowLimit = firstPage ? limit + 1 : limit;
        List<AuditLogListItem> rows = auditLogMapper.findAuditLogListItems(normalized, rowLimit);
        boolean hasExtraRow = rows.size() > limit;
        AuditLogCounts counts = firstPage && !hasExtraRow
                ? countCompletePage(rows)
                : auditLogMapper.countAuditLogsByStatus(normalized);
        List<AuditLogListItem> pageRows = hasExtraRow ? rows.subList(0, limit) : rows;
        return new AuditLogSummaryPage(pageRows, counts.total(), counts.successCount(), counts.failedCount(),
                limit, offset);
    }

    private static AuditLogCounts countCompletePage(List<AuditLogListItem> rows) {
        long success = 0;
        long failed = 0;
        for (AuditLogListItem row : rows) {
            String status = row.status();
            if ("SUCCESS".equals(status)) success++;
            else if ("FAILED".equals(status) || "ERROR".equals(status)) failed++;
        }
        return new AuditLogCounts(rows.size(), success, failed);
    }

    public record AuditLogSummaryPage(List<AuditLogListItem> logs, long total, long successCount, long failedCount,
                                      int limit, int offset) {
    }

    public Map<String, Object> getUserStatistics(String userId) {
        return getSubjectStatistics("userId", userId, auditLogMapper::summarizeUserAuditLogs);
    }

    public Map<String, Object> getAgentStatistics(String agentId) {
        return getSubjectStatistics("agentId", agentId, auditLogMapper::summarizeAgentAuditLogs);
    }

    public Map<String, Object> getTeamStatistics(String teamId) {
        return getSubjectStatistics("teamId", teamId, auditLogMapper::summarizeTeamAuditLogs);
    }

    private Map<String, Object> getSubjectStatistics(String idField, String id,
                                                    BiFunction<String, String, SubjectStatistics> query) {
        Map<String, Object> statistics = new HashMap<>();
        if (!hasText(id)) return statistics;
        String normalizedId = id.trim();
        SubjectStatistics result = query.apply(normalizedId, cutoffDaysAgo(RECENT_DAYS));
        statistics.put("totalOperations", (int) result.totalOperations());
        statistics.put("recentOperations", (int) result.recentOperations());
        statistics.put("lastOperation", result.lastOperation());
        statistics.put(idField, normalizedId);
        return statistics;
    }

    private static String cutoffDaysAgo(int days) {
        // Audit timestamps are written in the application's local time, not SQLite's UTC time.
        return DATE_TIME_FORMAT.format(LocalDateTime.now().minusDays(days));
    }

    public List<Map<String, Object>> getOperationStatistics(Integer days) {
        List<Map<String, Object>> rows;
        // 操作分布未指定天数时统计全部历史，趋势图仍使用默认范围。
        if (days == null) {
            rows = auditLogMapper.countAuditLogsByOperationType(null, null);
        } else {
            StatisticsWindow window = statisticsWindow(days);
            rows = auditLogMapper.countAuditLogsByOperationType(window.startTime(), window.endExclusiveTime());
        }
        return statisticsRowsOrEmpty(rows);
    }

    public List<AuditTrendDay> getTrendStatistics(Integer days) {
        StatisticsWindow window = statisticsWindow(days);
        List<DailyCount> rows = statisticsRowsOrEmpty(
                auditLogMapper.countAuditLogsByDay(window.startTime(), window.endExclusiveTime()));
        Map<String, Integer> countsByDay = new HashMap<>();
        for (DailyCount row : rows) {
            if (row.day() != null) countsByDay.put(row.day(), (int) row.count());
        }

        // 即使没有统计记录，也补齐查询窗口内的日期，避免趋势图漏掉零操作日。
        List<AuditTrendDay> trend = new ArrayList<>();
        for (LocalDate day = window.startInclusive(); day.isBefore(window.endExclusive()); day = day.plusDays(1)) {
            String dayKey = DAY_KEY_FORMAT.format(day);
            trend.add(new AuditTrendDay(DAY_LABEL_FORMAT.format(day), dayKey, countsByDay.getOrDefault(dayKey, 0)));
        }
        return trend;
    }

    private static <T> List<T> statisticsRowsOrEmpty(List<T> rows) {
        return rows != null ? rows : List.of();
    }

    /** 短日期用于展示，完整日期用于跨年时区分数据点。 */
    public record AuditTrendDay(String date, String day, int count) {
    }

    /**
     * 删除指定天数之前的旧日志
     */
    public Integer deleteOldAuditLogs(int days) {
        if (days <= 0) throw new IllegalArgumentException("days 必须是正整数");
        LocalDateTime cutoff = LocalDateTime.now().minusDays(days);
        // SQLite 以日期文本比较；公元前的截止日不应被格式化为未来年份。
        if (cutoff.getYear() < 1) return 0;
        return defaultCount(auditLogMapper.deleteOldAuditLogs(DATE_TIME_FORMAT.format(cutoff)));
    }

    public Integer deleteAuditLogsByIds(List<String> logIds) {
        if (logIds == null || logIds.isEmpty()) {
            return 0;
        }
        List<String> normalizedIds = logIds.stream()
                .filter(this::hasText)
                .map(String::trim)
                .distinct()
                .toList();
        if (normalizedIds.isEmpty()) {
            return 0;
        }
        return defaultCount(auditLogMapper.deleteAuditLogsByIds(normalizedIds));
    }

    /** 返回原子删除语句实际删除的日志数。 */
    public int deleteAuditLogsByFilter(AuditLogQuery query) {
        AuditLogQuery normalizedQuery = normalizeQuery(query);
        if (!hasDeleteFilter(normalizedQuery)) {
            throw new IllegalArgumentException("按筛选条件删除至少需要一个筛选条件");
        }
        return defaultCount(auditLogMapper.deleteAuditLogsByFilter(normalizedQuery));
    }

    public boolean hasDeleteFilter(AuditLogQuery query) {
        if (query == null) {
            return false;
        }
        return hasText(query.getUserId())
                || hasText(query.getUserName())
                || hasText(query.getAgentId())
                || hasText(query.getAgentName())
                || hasText(query.getSessionId())
                || hasText(query.getOperationType())
                || hasText(query.getStatus())
                || hasText(query.getClientIp())
                || hasText(query.getKeyword())
                || hasText(query.getRemark())
                || hasText(query.getStartTime())
                || hasText(query.getEndTime());
    }

    private static String startOfDay(LocalDate day) {
        return day.atStartOfDay().format(DATE_TIME_FORMAT);
    }

    private static StatisticsWindow statisticsWindow(Integer days) {
        int dayCount = days == null || days <= 0 ? RECENT_DAYS : Math.min(days, MAX_STATISTICS_DAYS);
        LocalDate endExclusive = LocalDate.now().plusDays(1);
        return new StatisticsWindow(endExclusive.minusDays(dayCount), endExclusive);
    }

    /** 按应用时区统计完整日历日，含当天，不含次日零点。 */
    private record StatisticsWindow(LocalDate startInclusive, LocalDate endExclusive) {
        String startTime() {
            return startOfDay(startInclusive);
        }

        String endExclusiveTime() {
            return startOfDay(endExclusive);
        }
    }

    private AuditLogQuery normalizeQuery(AuditLogQuery query) {
        return query == null ? AuditLogQuery.page(null, null) : query.normalized();
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private int defaultCount(Integer count) {
        return count != null ? count : 0;
    }
}
