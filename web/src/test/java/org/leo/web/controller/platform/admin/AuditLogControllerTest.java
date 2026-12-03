package org.leo.web.controller.platform.admin;

import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.mapping.Environment;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.leo.core.entity.AuditLog;
import org.leo.core.entity.AuditLogQuery;
import org.leo.core.entity.User;
import org.leo.dao.mapper.AuditLogMapper;
import org.leo.dao.mapper.SystemConfigMapper;
import org.leo.service.audit.AuditLogService;
import org.leo.service.audit.AuditPolicyService;
import org.leo.service.config.SystemConfigService;
import org.leo.web.config.ApiResponseStatusAdvice;
import org.leo.web.config.GlobalExceptionHandler;
import org.leo.web.infrastructure.audit.WebAuditRecorder;
import org.leo.web.security.PermissionService;
import org.leo.web.testing.SqliteTestDatabase;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.contains;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AuditLogControllerTest {
    private final PermissionService permissions = mock(PermissionService.class);
    private final WebAuditRecorder auditRecorder = mock(WebAuditRecorder.class);

    @BeforeEach
    void setUp() {
        when(permissions.requireLogin(any())).thenReturn(new User());
    }

    @ParameterizedTest
    @ValueSource(strings = {"/cleanup", "/delete", "/delete-filtered"})
    void rejectsGetForAuditWriteEndpointsWithoutDispatchingTheOperation(String suffix) throws Exception {
        var logs = mock(AuditLogService.class);
        var policy = mock(AuditPolicyService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new AuditLogController(logs, policy, permissions, auditRecorder))
                .setControllerAdvice(new GlobalExceptionHandler(), new ApiResponseStatusAdvice()).build();

        mvc.perform(get("/platform/admin/audit-logs" + suffix))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"))
                .andExpect(jsonPath("$.code").value(405));

        verifyNoInteractions(logs, policy, auditRecorder);
    }

    @Test
    void summaryPageProjectsListFieldsAndAggregatesTheSameFilteredRows(@TempDir Path temp) throws Exception {
        var source = SqliteTestDatabase.create(temp.resolve("audit-summary.db"));
        new JdbcTemplate(source).update("""
                INSERT INTO audit_logs (log_id, user_id, user_name, agent_id, agent_name, operation_type,
                                        operation_name, operation_path, status, client_ip, session_id,
                                        request_params, response_message, create_time)
                VALUES ('a', 'user-a', 'Alice', 'node', 'Node', 'TEST', 'Test', 'path', 'SUCCESS',
                        '192.0.2.1', 'session-a', 'fixture-marker', 'fixture-message', '2026-10-01 00:00:00'),
                       ('b', 'user-a', NULL, NULL, NULL, 'TEST', 'Test', NULL, 'FAILED',
                        NULL, NULL, NULL, 'fixture-marker', '2026-10-01 00:00:00'),
                       ('c', 'user-a', NULL, NULL, NULL, 'TEST', 'Test', NULL, 'ERROR',
                        NULL, NULL, 'fixture-marker', NULL, '2026-10-01 00:00:00'),
                       ('d', 'user-a', NULL, NULL, NULL, 'TEST', 'Test', NULL, 'PENDING',
                        NULL, NULL, 'fixture-marker', NULL, '2026-10-01 00:00:00'),
                       ('e', 'user-b', NULL, NULL, NULL, 'TEST', 'Test', NULL, 'SUCCESS',
                        NULL, NULL, 'fixture-marker', NULL, '2026-10-01 00:00:00'),
                       ('f', 'user-b', NULL, NULL, NULL, 'TEST', 'Test', NULL, NULL,
                        NULL, NULL, 'fixture-marker', NULL, '2026-10-01 00:00:00'),
                       ('g', 'user-b', NULL, NULL, NULL, 'TEST', 'Test', NULL, 'success',
                        NULL, NULL, 'fixture-marker', NULL, '2026-10-01 00:00:00')
                """);
        var configuration = SqliteTestDatabase.myBatisConfiguration(source);
        configuration.addMapper(AuditLogMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession(true)) {
            var mapper = mock(AuditLogMapper.class, delegatesTo(session.getMapper(AuditLogMapper.class)));
            var storedMvc = MockMvcBuilders.standaloneSetup(new AuditLogController(
                    new AuditLogService(mapper), mock(AuditPolicyService.class), permissions, auditRecorder)).build();
            String path = "/platform/admin/audit-logs";

            storedMvc.perform(get(path).param("limit", "1").param("offset", "3")
                            .param("userId", " user-a ").param("keyword", "fixture-marker"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.total").value(4))
                    .andExpect(jsonPath("$.data.successCount").value(1))
                    .andExpect(jsonPath("$.data.failedCount").value(2))
                    .andExpect(jsonPath("$.data.limit").value(1))
                    .andExpect(jsonPath("$.data.offset").value(3))
                    .andExpect(jsonPath("$.data.logs.length()").value(1))
                    .andExpect(jsonPath("$.data.logs[0].logId").value("a"))
                    .andExpect(jsonPath("$.data.logs[0].userName").value("Alice"))
                    .andExpect(jsonPath("$.data.logs[0].agentName").value("Node"))
                    .andExpect(jsonPath("$.data.logs[0].clientIp").value("192.0.2.1"))
                    .andExpect(jsonPath("$.data.logs[0].sessionId").doesNotHaveJsonPath())
                    .andExpect(jsonPath("$.data.logs[0].requestParams").doesNotHaveJsonPath())
                    .andExpect(jsonPath("$.data.logs[0].responseMessage").doesNotHaveJsonPath());
            verify(mapper).findAuditLogListItems(any(), eq(1));
            verify(mapper).countAuditLogsByStatus(any());
            verifyNoMoreInteractions(mapper);
            verify(permissions).requireAdmin(any(User.class));

            for (String status : List.of("SUCCESS", "ERROR", "success")) {
                boolean succeeded = status.equals("SUCCESS");
                storedMvc.perform(get(path).param("status", status).param("offset", "20"))
                        .andExpect(jsonPath("$.data.logs").isEmpty())
                        .andExpect(jsonPath("$.data.total").value(succeeded ? 2 : 1))
                        .andExpect(jsonPath("$.data.successCount").value(succeeded ? 2 : 0))
                        .andExpect(jsonPath("$.data.failedCount").value(status.equals("ERROR") ? 1 : 0));
            }

            clearInvocations(mapper);
            storedMvc.perform(get(path).param("userId", "missing")
                            .param("limit", "bad").param("offset", "2147483648"))
                    .andExpect(jsonPath("$.data.logs").isEmpty())
                    .andExpect(jsonPath("$.data.limit").value(50))
                    .andExpect(jsonPath("$.data.offset").value(0))
                    .andExpect(jsonPath("$.data.total").value(0))
                    .andExpect(jsonPath("$.data.successCount").value(0))
                    .andExpect(jsonPath("$.data.failedCount").value(0));
            storedMvc.perform(get(path).param("limit", "4")
                            .param("userId", "user-a").param("keyword", "fixture-marker"))
                    .andExpect(jsonPath("$.data.logs.length()").value(4))
                    .andExpect(jsonPath("$.data.total").value(4))
                    .andExpect(jsonPath("$.data.successCount").value(1))
                    .andExpect(jsonPath("$.data.failedCount").value(2));
            storedMvc.perform(get(path).param("userId", "user-b")
                            .param("limit", "2001").param("offset", "-4"))
                    .andExpect(jsonPath("$.data.limit").value(1000))
                    .andExpect(jsonPath("$.data.offset").value(0))
                    .andExpect(jsonPath("$.data.logs.length()").value(3))
                    .andExpect(jsonPath("$.data.total").value(3))
                    .andExpect(jsonPath("$.data.successCount").value(1))
                    .andExpect(jsonPath("$.data.failedCount").value(0));
            verify(mapper).findAuditLogListItems(any(), eq(51));
            verify(mapper).findAuditLogListItems(any(), eq(1001));
            verify(mapper).findAuditLogListItems(any(), eq(5));
            verify(mapper, never()).countAuditLogsByStatus(any());

            storedMvc.perform(get(path).param("limit", "2").param("userId", "user-a"))
                    .andExpect(jsonPath("$.data.logs.length()").value(2))
                    .andExpect(jsonPath("$.data.logs[0].logId").value("d"))
                    .andExpect(jsonPath("$.data.logs[1].logId").value("c"))
                    .andExpect(jsonPath("$.data.total").value(4))
                    .andExpect(jsonPath("$.data.successCount").value(1))
                    .andExpect(jsonPath("$.data.failedCount").value(2));
            verify(mapper).findAuditLogListItems(any(), eq(3));
            verify(mapper).countAuditLogsByStatus(any());

            storedMvc.perform(get(path).param("sessionId", "session-a"))
                    .andExpect(jsonPath("$.data.total").value(1))
                    .andExpect(jsonPath("$.data.logs[0].logId").value("a"));
            storedMvc.perform(get(path + "/detail").param("logId", "a"))
                    .andExpect(jsonPath("$.data.requestParams").value("fixture-marker"))
                    .andExpect(jsonPath("$.data.responseMessage").value("fixture-message"));
        }
    }

    @Test
    void cleanupDeletesOnlyRowsBeforeTheLocalRetentionBoundary(@TempDir Path temp) {
        var source = SqliteTestDatabase.create(temp.resolve("audit-retention.db"));
        var jdbc = new JdbcTemplate(source);
        jdbc.update("""
                INSERT INTO audit_logs (log_id, operation_type, operation_name, create_time)
                VALUES ('old', 'TEST', 'Test', '2026-10-01 11:59:59'),
                       ('boundary', 'TEST', 'Test', '2026-10-01 12:00:00'),
                       ('new', 'TEST', 'Test', '2026-10-01 12:00:01')
                """);
        var configuration = SqliteTestDatabase.myBatisConfiguration(source);
        configuration.addMapper(AuditLogMapper.class);
        var applicationNow = LocalDateTime.of(2026, 10, 8, 12, 0);
        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession(true);
             var clock = mockStatic(LocalDateTime.class, CALLS_REAL_METHODS)) {
            clock.when(LocalDateTime::now).thenReturn(applicationNow);
            var stored = new AuditLogService(session.getMapper(AuditLogMapper.class));
            assertEquals(1, stored.deleteOldAuditLogs(7));
        }
        assertEquals(List.of("boundary", "new"),
                jdbc.queryForList("SELECT log_id FROM audit_logs ORDER BY create_time", String.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "0", "-1", "7.5", "2147483648", "\"7\"", "\"invalid\""})
    void rejectsInvalidExplicitRetentionWithoutDeletingOrRecordingCleanup(String days) throws Exception {
        var logs = mock(AuditLogService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new AuditLogController(logs, mock(AuditPolicyService.class), permissions, auditRecorder))
                .setControllerAdvice(new GlobalExceptionHandler(), new ApiResponseStatusAdvice()).build();

        mvc.perform(post("/platform/admin/audit-logs/cleanup").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"days\":" + days + "}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("days 必须是正整数"));
        verifyNoInteractions(logs, auditRecorder);
    }

    @Test
    void omittedRetentionUsesTheDefaultAndValidIntegerKeepsItsValue() throws Exception {
        var logs = mock(AuditLogService.class);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new AuditLogController(logs, mock(AuditPolicyService.class), permissions, auditRecorder))
                .setControllerAdvice(new GlobalExceptionHandler(), new ApiResponseStatusAdvice()).build();

        mvc.perform(post("/platform/admin/audit-logs/cleanup").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.days").value(30));
        mvc.perform(post("/platform/admin/audit-logs/cleanup").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"days\":7}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.days").value(7));
        verify(logs).deleteOldAuditLogs(30);
        verify(logs).deleteOldAuditLogs(7);
    }

    @Test
    void unexpectedAuditFailuresReturnTraceIdsWithoutExposingStorageDetails() throws Exception {
        var logs = mock(AuditLogService.class);
        when(logs.getSummaryPage(any())).thenThrow(new IllegalStateException("internal storage details"));
        when(logs.deleteOldAuditLogs(7)).thenThrow(new IllegalArgumentException("internal cleanup details"));
        MockMvc errorMvc = MockMvcBuilders.standaloneSetup(
                        new AuditLogController(logs, mock(AuditPolicyService.class), permissions, auditRecorder))
                .setControllerAdvice(new GlobalExceptionHandler(), new ApiResponseStatusAdvice()).build();
        errorMvc.perform(get("/platform/admin/audit-logs"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.msg").value("获取审计日志列表失败"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
        errorMvc.perform(post("/platform/admin/audit-logs/cleanup").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"days\":7}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.msg").value("清理审计日志失败"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
        errorMvc.perform(post("/platform/admin/audit-logs/delete-filtered").contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.msg").value("confirm参数必须为DELETE"))
                .andExpect(jsonPath("$.traceId").doesNotHaveJsonPath());
    }

    @Test
    void selectedDeletionAcceptsOnlyAnArrayOfLogIds() throws Exception {
        var logs = mock(AuditLogService.class);
        when(logs.deleteAuditLogsByIds(List.of("a", "b"))).thenReturn(2);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                        new AuditLogController(logs, mock(AuditPolicyService.class), permissions, auditRecorder))
                .setControllerAdvice(new ApiResponseStatusAdvice()).build();
        String path = "/platform/admin/audit-logs/delete";
        for (String ids : List.of("\"a,b\"", "7", "[\"a\",7]", "[]")) {
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"logIds\":" + ids + "}"))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(logs);

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"logIds\":[\" a \",\"b\",\"a\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted").value(2))
                .andExpect(jsonPath("$.data.logIds.length()").value(2));
        verify(logs).deleteAuditLogsByIds(List.of("a", "b"));
    }

    @Test
    void filteredDeletionReportsActualRowsAndRecordsTheAdministratorEvenWhenAuditIsOff(@TempDir Path temp)
            throws Exception {
        var source = SqliteTestDatabase.create(temp.resolve("audit-delete.db"));
        var jdbc = new JdbcTemplate(source);
        jdbc.update("""
                INSERT INTO audit_logs (log_id, operation_type, operation_name, status, create_time)
                VALUES ('remove', 'FIXTURE', 'Test', 'FAILED', '2026-10-01 00:00:00'),
                       ('keep', 'FIXTURE', 'Test', 'SUCCESS', '2026-10-01 00:00:00')
                """);
        var configuration = SqliteTestDatabase.myBatisConfiguration(source);
        configuration.addMapper(AuditLogMapper.class);
        var settings = mock(SystemConfigService.class);
        when(settings.getString(eq(AuditPolicyService.CONFIG_KEY_AUDIT_MODE), anyString()))
                .thenReturn(AuditPolicyService.MODE_OFF);
        var policy = new AuditPolicyService(settings);
        assertEquals(AuditPolicyService.MODE_OFF, policy.getMode());
        var actor = new User();
        actor.setUserId("fixture-admin");
        when(permissions.getCurrentUser(any())).thenReturn(actor);

        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession(true)) {
            var logs = new AuditLogService(session.getMapper(AuditLogMapper.class));
            var mvc = MockMvcBuilders.standaloneSetup(
                            new AuditLogController(logs, policy, permissions, new WebAuditRecorder(logs, policy)))
                    .setControllerAdvice(new ApiResponseStatusAdvice()).build();
            String path = "/platform/admin/audit-logs/delete-filtered";
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"confirm\":\"DELETE\",\"status\":\" \"}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"confirm\":\"DELETE\",\"status\":\" FAILED \"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.matched").value(1))
                    .andExpect(jsonPath("$.data.deleted").value(1))
                    .andExpect(jsonPath("$.data.filter.status").value("FAILED"));
        }
        assertEquals(List.of("keep"),
                jdbc.queryForList("SELECT log_id FROM audit_logs WHERE operation_type='FIXTURE'", String.class));
        assertEquals("fixture-admin", jdbc.queryForObject(
                "SELECT user_id FROM audit_logs WHERE operation_type=? AND operation_path='filtered:1'",
                String.class, AuditPolicyService.OPERATION_AUDIT_LOG_DELETE));
    }

    @Test
    void summaryRowsAndCountsShareOneSnapshotDuringConcurrentInsert(@TempDir Path temp) {
        var source = SqliteTestDatabase.create(temp.resolve("audit-snapshot.db"));
        var jdbc = new JdbcTemplate(source);
        assertEquals("wal", jdbc.queryForObject("PRAGMA journal_mode=WAL", String.class));
        String insert = """
                INSERT INTO audit_logs (log_id, operation_type, operation_name, create_time)
                VALUES (?, 'TEST', 'Test', '2026-10-01 00:00:00')
                """;
        jdbc.update(insert, "first");
        jdbc.update(insert, "earlier");
        var configuration = new org.apache.ibatis.session.Configuration(
                new Environment("audit-snapshot", new SpringManagedTransactionFactory(), source));
        configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(AuditLogMapper.class);
        var template = new SqlSessionTemplate(new SqlSessionFactoryBuilder().build(configuration));
        var delegate = template.getMapper(AuditLogMapper.class);
        var mapper = mock(AuditLogMapper.class, delegatesTo(delegate));
        doAnswer(call -> {
            var rows = delegate.findAuditLogListItems(call.getArgument(0), call.getArgument(1));
            // 绕开当前 Spring 事务，以另一个连接在两次读取之间提交。
            try (var connection = source.getConnection(); var statement = connection.prepareStatement(insert)) {
                statement.setString(1, "second");
                assertEquals(1, statement.executeUpdate());
            }
            return rows;
        }).when(mapper).findAuditLogListItems(any(), anyInt());

        try (var context = new AnnotationConfigApplicationContext()) {
            context.register(AuditReadTransactions.class);
            context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(source));
            context.registerBean(AuditLogMapper.class, () -> mapper);
            context.registerBean(AuditLogService.class);
            context.refresh();

            var page = context.getBean(AuditLogService.class).getSummaryPage(AuditLogQuery.page(1, 0));
            assertEquals(List.of("first"), page.logs().stream().map(row -> row.logId()).toList());
            assertEquals(2, page.total());
            assertEquals(2, page.successCount());
            verify(mapper).findAuditLogListItems(any(), eq(2));
            verify(mapper).countAuditLogsByStatus(any());
        }
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs", Integer.class));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class AuditReadTransactions {
    }

    @Test
    void modePathSupportsReadingAndUpdatingTheAuditMode() throws Exception {
        var config = mock(SystemConfigService.class);
        when(config.getString(AuditPolicyService.CONFIG_KEY_AUDIT_MODE, AuditPolicyService.MODE_ON))
                .thenReturn(AuditPolicyService.MODE_ON);
        var policy = new AuditPolicyService(config);
        var mvc = MockMvcBuilders.standaloneSetup(
                new AuditLogController(mock(AuditLogService.class), policy, permissions, auditRecorder)).build();
        String path = "/platform/admin/audit-logs/mode";

        mvc.perform(get(path))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("on"));
        verify(config, never()).setString(anyString(), anyString(), anyString());
        verifyNoInteractions(auditRecorder);

        mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\" OFF \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("off"))
                .andExpect(jsonPath("$.data.label").value("完全关闭"))
                .andExpect(jsonPath("$.data.options[*].value").value(contains("on", "write", "off")))
                .andExpect(jsonPath("$.data.options[*].label").value(contains("开启", "关闭低风险读操作", "完全关闭")));
        verify(config).setString(eq(AuditPolicyService.CONFIG_KEY_AUDIT_MODE), eq("off"), anyString());
        verify(auditRecorder).logSystemOperation(any(), eq(AuditPolicyService.OPERATION_AUDIT_MODE_CHANGE),
                eq("变更审计模式"), eq(path), eq(Map.of("oldMode", "on", "newMode", "off", "newModeLabel", "完全关闭")),
                eq(200), eq("审计模式已更新为完全关闭"), eq("SUCCESS"), isNull(), any(), eq(true));
    }

    @Test
    void failedAuditConfigurationWriteKeepsThePersistedAndCachedMode(@TempDir Path temp) throws Exception {
        var source = SqliteTestDatabase.create(temp.resolve("audit-config.db"));
        var configuration = SqliteTestDatabase.myBatisConfiguration(source);
        configuration.addMapper(SystemConfigMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession(true)) {
            var config = new SystemConfigService(session.getMapper(SystemConfigMapper.class));
            config.setString(AuditPolicyService.CONFIG_KEY_AUDIT_MODE, AuditPolicyService.MODE_ON, "fixture");
            config.setString(AuditPolicyService.CONFIG_KEY_AUDIT_MODE, AuditPolicyService.MODE_WRITE, "fixture");
            new JdbcTemplate(source).execute("""
                    CREATE TRIGGER skip_fixture_config BEFORE UPDATE ON system_configs
                    BEGIN SELECT RAISE(IGNORE); END
                    """);
            var policy = new AuditPolicyService(config);
            MockMvc storedMvc = MockMvcBuilders.standaloneSetup(
                            new AuditLogController(mock(AuditLogService.class), policy, permissions, auditRecorder))
                    .setControllerAdvice(new GlobalExceptionHandler(), new ApiResponseStatusAdvice()).build();

            storedMvc.perform(post("/platform/admin/audit-logs/mode")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"on\"}"))
                    .andExpect(status().isInternalServerError())
                    .andExpect(jsonPath("$.code").value(500))
                    .andExpect(jsonPath("$.msg").value("更新审计模式失败"))
                    .andExpect(jsonPath("$.traceId").isNotEmpty());
            storedMvc.perform(post("/platform/admin/audit-logs/mode")
                            .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"invalid\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.msg").value("不支持的审计模式: invalid"));

            assertEquals(AuditPolicyService.MODE_WRITE, config.getString(AuditPolicyService.CONFIG_KEY_AUDIT_MODE, null));
            assertEquals(AuditPolicyService.MODE_WRITE, policy.getMode());
        }
    }

    @Test
    void olderAuditConfigurationReadDoesNotOverwriteACompletedUpdate() throws Exception {
        var config = mock(SystemConfigService.class);
        var policy = new AuditPolicyService(config);
        var readingOldMode = new CountDownLatch(1);
        var releaseRead = new CountDownLatch(1);
        when(config.getString(AuditPolicyService.CONFIG_KEY_AUDIT_MODE, AuditPolicyService.MODE_ON)).thenAnswer(call -> {
            readingOldMode.countDown();
            assertTrue(releaseRead.await(5, TimeUnit.SECONDS));
            return AuditPolicyService.MODE_WRITE;
        });

        var executor = Executors.newSingleThreadExecutor();
        try {
            var pendingRead = executor.submit(policy::getMode);
            assertTrue(readingOldMode.await(5, TimeUnit.SECONDS));
            assertEquals(AuditPolicyService.MODE_ON, policy.updateMode(AuditPolicyService.MODE_ON));
            releaseRead.countDown();

            assertEquals(AuditPolicyService.MODE_ON, pendingRead.get(5, TimeUnit.SECONDS));
            assertEquals(AuditPolicyService.MODE_ON, policy.getMode());
        } finally {
            releaseRead.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentAuditCacheMissesShareOneConfigurationRead() throws Exception {
        var config = mock(SystemConfigService.class);
        var policy = new AuditPolicyService(config);
        var readStarted = new CountDownLatch(1);
        var releaseRead = new CountDownLatch(1);
        when(config.getString(AuditPolicyService.CONFIG_KEY_AUDIT_MODE, AuditPolicyService.MODE_ON)).thenAnswer(call -> {
            if (readStarted.getCount() > 0) {
                readStarted.countDown();
                assertTrue(releaseRead.await(5, TimeUnit.SECONDS));
            }
            return AuditPolicyService.MODE_ON;
        });

        var firstRead = new FutureTask<>(policy::getMode);
        var secondRead = new FutureTask<>(policy::getMode);
        var loader = new Thread(firstRead, "audit-cache-loader-test");
        var follower = new Thread(secondRead, "audit-cache-follower-test");
        loader.start();
        try {
            assertTrue(readStarted.await(5, TimeUnit.SECONDS));
            follower.start();
            var threads = ManagementFactory.getThreadMXBean();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            // Release the load only after the follower has either waited for it or read the store independently.
            while (!secondRead.isDone() && System.nanoTime() - deadline < 0) {
                var info = threads.getThreadInfo(follower.getId());
                if (info != null && info.getLockOwnerId() == loader.getId()) break;
                Thread.sleep(1);
            }
            releaseRead.countDown();

            assertEquals(AuditPolicyService.MODE_ON, firstRead.get(5, TimeUnit.SECONDS));
            assertEquals(AuditPolicyService.MODE_ON, secondRead.get(5, TimeUnit.SECONDS));
            verify(config).getString(AuditPolicyService.CONFIG_KEY_AUDIT_MODE, AuditPolicyService.MODE_ON);
        } finally {
            releaseRead.countDown();
        }
    }

    @Test
    void teamStatisticsKeepTheOriginalAttributionAfterMembershipAndAccountChanges(@TempDir Path temp) throws Exception {
        var source = SqliteTestDatabase.create(temp.resolve("audit.db"));
        var jdbc = new JdbcTemplate(source);
        var transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        transaction.executeWithoutResult(status -> {
            jdbc.update("""
                    INSERT INTO users (user_id, user_name, password, team_id, create_time, update_time)
                    VALUES ('lead-a', 'lead-a', 'fixture', 'team-a', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
                           ('lead-b', 'lead-b', 'fixture', 'team-b', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
                           ('member', 'member', 'fixture', 'team-a', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """);
            jdbc.update("""
                    INSERT INTO teams (team_id, team_name, leader_id, create_time, update_time)
                    VALUES ('team-a', 'A', 'lead-a', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP),
                           ('team-b', 'B', 'lead-b', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """);
        });
        var configuration = SqliteTestDatabase.myBatisConfiguration(source);
        configuration.addMapper(AuditLogMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession(true)) {
            var stored = new AuditLogService(session.getMapper(AuditLogMapper.class));
            String older = "2000-01-02 03:04:05";
            String now = jdbc.queryForObject("SELECT datetime('now')", String.class);
            insertAudit(stored, "member", older);
            jdbc.update("UPDATE users SET team_id='team-b' WHERE user_id='member'");
            insertAudit(stored, "member", older);
            insertAudit(stored, "member", now);
            jdbc.update("DELETE FROM users WHERE user_id='member'");
            insertAudit(stored, "member", now);
            transaction.executeWithoutResult(status -> {
                jdbc.update("UPDATE users SET team_id=NULL WHERE user_id='lead-a'");
                jdbc.update("DELETE FROM teams WHERE team_id='team-a'");
            });

            MockMvc storedMvc = MockMvcBuilders.standaloneSetup(
                    new AuditLogController(stored, mock(AuditPolicyService.class), permissions, auditRecorder)).build();
            storedMvc.perform(get("/platform/admin/audit-logs/statistics/team").param("teamId", "team-a"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalOperations").value(1))
                    .andExpect(jsonPath("$.data.recentOperations").value(0))
                    .andExpect(jsonPath("$.data.lastOperation").value(older));
            storedMvc.perform(get("/platform/admin/audit-logs/statistics/team").param("teamId", "team-b"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalOperations").value(2))
                    .andExpect(jsonPath("$.data.recentOperations").value(1))
                    .andExpect(jsonPath("$.data.lastOperation").value(now));
            assertEquals(1, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM audit_logs WHERE actor_team_id IS NULL", Integer.class));
        }
    }

    @ParameterizedTest
    @CsvSource({"user, userId, user-a", "agent, agentId, agent-a", "team, teamId, team-a"})
    void subjectStatisticsUseTheApplicationClockAndKeepOneQuery(String subject, String idField, String id,
                                                                @TempDir Path temp) throws Exception {
        var source = SqliteTestDatabase.create(temp.resolve("audit.db"));
        var jdbc = new JdbcTemplate(source);
        var format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        var utcNow = LocalDateTime.parse(jdbc.queryForObject("SELECT CURRENT_TIMESTAMP", String.class), format);
        var applicationNow = utcNow.plusHours(8);
        var cutoff = applicationNow.minusDays(7);
        String latest = cutoff.format(format);
        jdbc.update("""
                INSERT INTO audit_logs (log_id, user_id, agent_id, actor_team_id, operation_type, operation_name, create_time)
                VALUES ('old', 'user-a', 'agent-a', 'team-a', 'TEST', 'Test', ?),
                       ('recent', 'user-a', 'agent-a', 'team-a', 'TEST', 'Test', ?),
                       ('other', 'user-b', 'agent-b', 'team-b', 'TEST', 'Test', ?)
                """, cutoff.minusSeconds(1).format(format), latest, applicationNow.format(format));
        var configuration = SqliteTestDatabase.myBatisConfiguration(source);
        configuration.addMapper(AuditLogMapper.class);
        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession(true);
             var clock = mockStatic(LocalDateTime.class, CALLS_REAL_METHODS)) {
            clock.when(LocalDateTime::now).thenReturn(applicationNow);
            var mapper = mock(AuditLogMapper.class, delegatesTo(session.getMapper(AuditLogMapper.class)));
            MockMvc storedMvc = MockMvcBuilders.standaloneSetup(new AuditLogController(
                    new AuditLogService(mapper), mock(AuditPolicyService.class), permissions, auditRecorder))
                    .setControllerAdvice(new ApiResponseStatusAdvice(), new GlobalExceptionHandler())
                    .build();
            String path = "/platform/admin/audit-logs/statistics/" + subject;

            storedMvc.perform(get(path).param(idField, " " + id + " "))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data." + idField).value(id))
                    .andExpect(jsonPath("$.data.totalOperations").value(2))
                    .andExpect(jsonPath("$.data.recentOperations").value(1))
                    .andExpect(jsonPath("$.data.lastOperation").value(latest));
            assertEquals(1, mockingDetails(mapper).getInvocations().size());
            storedMvc.perform(get(path).param(idField, "missing"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.totalOperations").value(0))
                    .andExpect(jsonPath("$.data.recentOperations").value(0))
                    .andExpect(jsonPath("$.data.lastOperation").hasJsonPath())
                    .andExpect(jsonPath("$.data.lastOperation").isEmpty());
            assertEquals(2, mockingDetails(mapper).getInvocations().size());

            storedMvc.perform(get(path).param(idField, " "))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.msg").value(idField + "参数不能为空"));
            assertEquals(2, mockingDetails(mapper).getInvocations().size());
        }
    }

    @Test
    void operationDistributionSupportsTheSameCalendarWindowAsTrendAndKeepsAllTimeAsDefault(@TempDir Path temp)
            throws Exception {
        var source = SqliteTestDatabase.create(temp.resolve("audit.db"));
        new JdbcTemplate(source).update("""
                INSERT INTO audit_logs (log_id, operation_type, operation_name, create_time)
                VALUES ('before', 'READ', 'Read', '2026-01-01 23:59:59'),
                       ('start', 'READ', 'Read', '2026-01-02 00:00:00'),
                       ('end', 'READ', 'Read', '2026-01-03 00:00:00')
                """);
        var configuration = SqliteTestDatabase.myBatisConfiguration(source);
        configuration.addMapper(AuditLogMapper.class);
        var today = LocalDate.of(2026, 1, 2);
        try (var session = new SqlSessionFactoryBuilder().build(configuration).openSession(true);
             var clock = mockStatic(LocalDate.class, CALLS_REAL_METHODS)) {
            clock.when(LocalDate::now).thenReturn(today);
            var stored = new AuditLogService(session.getMapper(AuditLogMapper.class));
            var storedMvc = MockMvcBuilders.standaloneSetup(
                    new AuditLogController(stored, mock(AuditPolicyService.class), permissions, auditRecorder)).build();
            String path = "/platform/admin/audit-logs/statistics/";
            storedMvc.perform(get(path + "operations")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].count").value(3));
            storedMvc.perform(get(path + "operations").param("days", "1")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].count").value(1));
            storedMvc.perform(get(path + "trend").param("days", "1")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].date").value("01-02"))
                    .andExpect(jsonPath("$.data[0].day").value("2026-01-02"))
                    .andExpect(jsonPath("$.data[0].count").value(1));
        }
    }

    private static void insertAudit(AuditLogService service, String userId, String timestamp) {
        AuditLog row = new AuditLog();
        row.setUserId(userId);
        row.setOperationType("TEST");
        row.setOperationName("Test");
        row.setCreateTime(timestamp);
        assertTrue(service.insertAuditLog(row));
    }
}
