package org.leo.web.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.leo.core.entity.Agent;
import org.leo.core.entity.User;
import org.leo.core.security.AccessPolicy;
import org.leo.core.session.AgentNodeSession;
import org.leo.service.agentnode.AgentService;
import org.leo.service.security.AgentAccessService;
import org.leo.service.user.UserService;
import org.leo.web.exception.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Objects;

import static org.leo.service.user.UserAccountPolicy.isEnabled;

/**
 * Web 层权限入口，负责把纯规则和需要查库的链路判断组合起来。
 */
@Service
public class PermissionService {

    /** 会话仅保存账号快照；请求身份仍须按现有流程复核。 */
    public static final String SESSION_ATTR_USER = "user";
    private static final String REQUEST_ATTR_VERIFIED_USER = PermissionService.class.getName() + ".verifiedUser";

    private record VerifiedUser(HttpSession session, User user, String userId, PermissionService verifier) {
        boolean hasIdentity(User current) {
            return current != null && Objects.equals(userId, current.getUserId());
        }

        boolean canReuse(PermissionService service, HttpSession currentSession, User currentUser) {
            return verifier == service && session == currentSession && user == currentUser
                    && hasIdentity(currentUser) && isEnabled(currentUser);
        }
    }

    private final AgentAccessService agentAccess;
    private final AgentService agentService;
    private final UserService userService;

    public PermissionService(AgentService agentService, UserService userService) {
        this(agentService, userService, new AgentAccessService(agentService, userService));
    }

    @Autowired
    public PermissionService(AgentService agentService, UserService userService, AgentAccessService agentAccess) {
        this.agentAccess = agentAccess;
        this.agentService = agentService;
        this.userService = userService;
    }

    public User getCurrentUser(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        HttpSession session = request.getSession(false);
        if (session == null) return null;
        User user = readSessionUser(session);
        if (user == null || user.getUserId() == null) return null;
        // 只复用当前请求已校验的对象；Session 替换、登出或身份变更后重新查库。
        Object verified = request.getAttribute(REQUEST_ATTR_VERIFIED_USER);
        if (verified instanceof VerifiedUser snapshot && snapshot.canReuse(this, session, user)) {
            return user;
        }
        User fresh = userService.getUserById(user.getUserId());
        if (!isEnabled(fresh) || !Objects.equals(user.getPassword(), fresh.getPassword())) {
            request.removeAttribute(REQUEST_ATTR_VERIFIED_USER);
            session.invalidate();
            return null;
        }
        session.setAttribute(SESSION_ATTR_USER, fresh);
        request.setAttribute(REQUEST_ATTR_VERIFIED_USER, new VerifiedUser(session, fresh, fresh.getUserId(), this));
        return fresh;
    }

    /** 控制器门面只接受当前请求中已经校验过的登录身份。 */
    public static PermissionService forVerifiedRequest(HttpServletRequest request) {
        if (request == null) return null;
        HttpSession session = request.getSession(false);
        Object verified = request.getAttribute(REQUEST_ATTR_VERIFIED_USER);
        if (session == null || !(verified instanceof VerifiedUser snapshot)
                || snapshot.session() != session
                || !snapshot.hasIdentity(readSessionUser(session))) {
            return null;
        }
        // 并发请求可能为同一会话刷新用户对象，仍需重新核对账号状态与凭据。
        PermissionService verifier = snapshot.verifier();
        return snapshot.hasIdentity(verifier.getCurrentUser(request)) ? verifier : null;
    }

    private static User readSessionUser(HttpSession session) {
        return session.getAttribute(SESSION_ATTR_USER) instanceof User user ? user : null;
    }

    public User requireLogin(HttpServletRequest request) {
        User user = getCurrentUser(request);
        if (user == null) {
            throw ApiException.unauthorized("用户未登录");
        }
        return user;
    }

    public void requireAdmin(User user) {
        if (!AccessPolicy.isAdmin(user)) {
            throw ApiException.forbidden("管理员权限不足");
        }
    }

    public void requireSessionAccess(AgentNodeSession session, User user, String sessionId) {
        if (!agentAccess.canAccessSession(session, user)) {
            throw ApiException.forbidden("无权限访问此会话: " + sessionId);
        }
    }

    public Agent requireAccessibleAgentChain(String agentId, User user) {
        String normalizedAgentId = requireText(agentId, "缺少 agentId");
        Agent agent = agentService.findAgentById(normalizedAgentId);
        if (agent == null) {
            throw ApiException.notFound("Agent不存在，agentId: " + normalizedAgentId);
        }
        if (!canAccessAgentChain(agent, user)) {
            throw ApiException.forbidden("无权限访问此Agent");
        }
        return agent;
    }

    public boolean canAccessAgentChain(Agent agent, User user) {
        return agentAccess.canAccessAgentChain(agent, user);
    }

    public static String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw ApiException.badRequest(message);
        }
        return value.trim();
    }
}
