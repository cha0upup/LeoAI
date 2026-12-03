package org.leo.web.infrastructure.audit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.leo.core.entity.AuditLog;
import org.leo.core.entity.Agent;
import org.leo.core.entity.User;
import org.leo.core.agent.AbstractAgentNode;
import org.leo.service.audit.AuditLogService;
import org.leo.service.audit.AuditPolicyService;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.Collections;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebAuditRecorderTest {

    private final AuditLogService logs = mock(AuditLogService.class);
    private final AuditPolicyService policy = mock(AuditPolicyService.class);
    private final WebAuditRecorder audit = new WebAuditRecorder(logs, policy);

    @Test
    void skipsIdentityReadAndWriteUnlessThePolicyAcceptsTheAuditEntry() {
        AbstractAgentNode node = mock(AbstractAgentNode.class);
        audit.logOperation(node, "TEST", "test", "/test", null, 200, "ok", null, null, "ip");
        audit.logSystemOperation(null, "TEST", "test", "/test", null,
                200, "ok", null, null, "127.0.0.1", false);
        verify(policy, times(2)).shouldRecord("TEST", false);
        verifyNoInteractions(node, logs);

        when(policy.shouldRecord("TEST", true)).thenReturn(true);
        audit.logSystemOperation(null, "TEST", "test", "/test", null, 200, "ok", null, null, "ip", true);
        verify(policy).shouldRecord("TEST", true);
        verify(logs).insertAuditLog(any(AuditLog.class));
    }

    @Test
    void preservesTheCallerResultWhenAnAuditWriteFails() {
        when(policy.shouldRecord("TEST", false)).thenReturn(true);
        when(logs.insertAuditLog(any(AuditLog.class))).thenThrow(new IllegalStateException("fixture write failed"));

        assertDoesNotThrow(() -> audit.logOperation(null, "TEST", "test", "/test", null,
                200, "ok", null, null, "ip"));
        assertDoesNotThrow(() -> audit.logSystemOperation(null, "TEST", "test", "/test", null,
                200, "ok", null, null, "ip", false));
        verify(logs, times(2)).insertAuditLog(any(AuditLog.class));
    }

    @Test
    void recordedAuditEntriesShareRedactionAndKeepTheirIdentity() {
        when(policy.shouldRecord("TEST", false)).thenReturn(true);
        User user = new User();
        user.setUserId("user");
        user.setUserName("name");
        Agent agent = new Agent();
        agent.setAgentId("agent");
        agent.setAgentName("host");
        AbstractAgentNode node = mock(AbstractAgentNode.class);
        when(node.getUser()).thenReturn(user);
        when(node.getAgent()).thenReturn(agent);
        Map<String, Object> params = Map.of("sessionId", 17,
                "url", "https://user:url-secret@example.test?token=query-secret", "nested", Map.of("api_key", "key-secret"));

        audit.logOperation(node, "TEST", "test", "/test", params, 200, "ok", null, null, "127.0.0.1");
        audit.logSystemOperation(user, "TEST", "test", "/test", params, 200, "ok", null, null, "127.0.0.1", false);

        ArgumentCaptor<AuditLog> captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(logs, times(2)).insertAuditLog(captured.capture());
        for (AuditLog record : captured.getAllValues()) {
            assertEquals("17", record.getSessionId());
            assertEquals("user", record.getUserId());
            assertEquals("name", record.getUserName());
            assertEquals("SUCCESS", record.getStatus());
            assertEquals("127.0.0.1", record.getClientIp());
            assertFalse(record.getRequestParams().contains("secret"));
            assertTrue(record.getRequestParams().contains("example.test"));
        }
        assertEquals("agent", captured.getAllValues().get(0).getAgentId());
        assertEquals("host", captured.getAllValues().get(0).getAgentName());
        assertNull(captured.getAllValues().get(1).getAgentId());
    }

    @ParameterizedTest
    @MethodSource("requestsWithoutSession")
    void missingSessionIdsStayNullForBothAuditEntries(Map<String, Object> params) {
        when(policy.shouldRecord("TEST", false)).thenReturn(true);
        audit.logOperation(null, "TEST", "test", "/test", params, 200, "ok", null, null, "ip");
        audit.logSystemOperation(null, "TEST", "test", "/test", params, 200, "ok", null, null, "ip", false);
        ArgumentCaptor<AuditLog> captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(logs, times(2)).insertAuditLog(captured.capture());
        for (AuditLog record : captured.getAllValues()) {
            assertNull(record.getSessionId());
            if (params == null) assertNull(record.getRequestParams());
            if (params != null && params.isEmpty()) assertEquals("{}", record.getRequestParams());
        }
    }

    private static Stream<Map<String, Object>> requestsWithoutSession() {
        return Stream.of(null, Map.of(), Collections.singletonMap("sessionId", null));
    }

    @Test
    void keepsRecordingWithRedactedTextWhenJsonSerializationFails() {
        when(policy.shouldRecord("TEST", false)).thenReturn(true);
        audit.logSystemOperation(null, "TEST", "test", "/test",
                Map.of("detail", new UnserializableParameter(), "token", "fixture-secret"),
                200, "ok", null, null, "ip", false);

        ArgumentCaptor<AuditLog> captured = ArgumentCaptor.forClass(AuditLog.class);
        verify(logs).insertAuditLog(captured.capture());
        String params = captured.getValue().getRequestParams();
        assertTrue(params.contains("detail=plain-text"));
        assertTrue(params.contains("token=***"));
        assertFalse(params.contains("fixture-secret"));
    }

    public static final class UnserializableParameter {
        public String getValue() {
            throw new IllegalStateException("fixture serialization failed");
        }

        @Override
        public String toString() {
            return "plain-text";
        }
    }

}
