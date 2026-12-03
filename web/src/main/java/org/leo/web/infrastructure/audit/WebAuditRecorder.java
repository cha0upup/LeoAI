package org.leo.web.infrastructure.audit;

import org.leo.core.agent.AbstractAgentNode;
import org.leo.core.entity.Agent;
import org.leo.core.entity.AuditLog;
import org.leo.core.entity.User;
import org.leo.service.audit.AuditLogService;
import org.leo.service.audit.AuditParameterSanitizer;
import org.leo.service.audit.AuditPolicyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.function.Consumer;

/** 按审计策略记录 Web 操作。审计写入失败不改变已执行操作的结果。 */
@Component
public class WebAuditRecorder {
    private static final Logger logger = LoggerFactory.getLogger(WebAuditRecorder.class);

    private final AuditLogService auditLogService;
    private final AuditPolicyService auditPolicyService;

    public WebAuditRecorder(AuditLogService auditLogService, AuditPolicyService auditPolicyService) {
        this.auditLogService = auditLogService;
        this.auditPolicyService = auditPolicyService;
    }

    public void logOperation(AbstractAgentNode agentNode,
                             String operationType,
                             String operationName,
                             String operationPath,
                             Map<String, Object> requestParams,
                             Integer responseCode,
                             String responseMessage,
                             String status,
                             String errorMessage,
                             String clientIp) {
        record(operationType, operationName, operationPath, requestParams, responseCode, responseMessage,
                status, errorMessage, clientIp, false, "记录审计日志失败",
                auditLog -> fillNodeIdentity(auditLog, agentNode));
    }

    /**
     * 记录系统侧操作，不要求绑定 Agent 会话。
     */
    public void logSystemOperation(User user,
                                   String operationType,
                                   String operationName,
                                   String operationPath,
                                   Map<String, Object> requestParams,
                                   Integer responseCode,
                                   String responseMessage,
                                   String status,
                                   String errorMessage,
                                   String clientIp,
                                   boolean forceRecord) {
        record(operationType, operationName, operationPath, requestParams, responseCode, responseMessage,
                status, errorMessage, clientIp, forceRecord, "记录系统审计日志失败",
                auditLog -> fillActor(auditLog, user));
    }

    private static void fillNodeIdentity(AuditLog auditLog, AbstractAgentNode agentNode) {
        if (agentNode == null) return;
        fillActor(auditLog, agentNode.getUser());
        Agent agent = agentNode.getAgent();
        if (agent != null) {
            auditLog.setAgentId(agent.getAgentId());
            auditLog.setAgentName(agent.getAgentName());
        }
    }

    private static void fillActor(AuditLog auditLog, User user) {
        if (user != null) {
            auditLog.setUserId(user.getUserId());
            auditLog.setUserName(user.getUserName());
        }
    }

    private void record(String operationType, String operationName, String operationPath,
                        Map<String, Object> requestParams, Integer responseCode, String responseMessage,
                        String status, String errorMessage, String clientIp, boolean forceRecord,
                        String failureMessage, Consumer<AuditLog> fillIdentity) {
        try {
            if (!auditPolicyService.shouldRecord(operationType, forceRecord)) return;

            AuditLog auditLog = new AuditLog();
            fillIdentity.accept(auditLog);
            auditLog.setOperationType(operationType);
            auditLog.setOperationName(operationName);
            auditLog.setOperationPath(operationPath);

            Object sessionId = requestParams == null ? null : requestParams.get("sessionId");
            if (sessionId != null) {
                auditLog.setSessionId(sessionId.toString());
            }
            auditLog.setRequestParams(AuditParameterSanitizer.serializeForAudit(requestParams));

            auditLog.setResponseCode(responseCode);
            auditLog.setResponseMessage(responseMessage);
            auditLog.setStatus(status != null ? status : "SUCCESS");
            auditLog.setErrorMessage(errorMessage);
            auditLog.setClientIp(clientIp);

            auditLogService.insertAuditLog(auditLog);
        } catch (Exception error) {
            logger.error("{}: {}", failureMessage, error.getMessage(), error);
        }
    }
}
