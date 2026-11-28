package org.leo.web.controller.platform.admin;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.servlet.http.HttpServletRequest;
import org.leo.core.entity.User;
import org.leo.core.util.ApiResponse;
import org.leo.core.util.PasswordUtil;
import org.leo.service.user.PasswordPolicy;
import org.leo.service.user.UserService;
import org.leo.service.user.UserViews;
import org.leo.web.security.PermissionService;
import org.leo.web.security.RoleAwareAdminEndpoint;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

import static org.leo.service.user.UserAccountPolicy.isBuiltInAdmin;
import static org.leo.service.user.UserAccountPolicy.isValidStatus;
import static org.leo.service.user.UserAccountPolicy.normalizePrivilege;
import static org.leo.service.user.UserAccountPolicy.normalizeStatus;

/**
 * 用户管理控制器。
 *
 * <p>权限规则：
 * <ul>
 *   <li>admin  — 可查询所有用户与 Agent，可创建任意角色用户，可删除非 admin 用户</li>
 *   <li>leader — 可查询自己团队内的用户；可创建 normal 用户到自己团队；可删除自己团队内的 normal 用户</li>
 *   <li>normal — 无管理权限，只能查询自己的信息</li>
 * </ul>
 */
@RestController
@RequestMapping("/platform/admin")
@RoleAwareAdminEndpoint
public class UserController {

    private static final int MAX_USERNAME_LENGTH = 100;
    private static final int MAX_EMAIL_LENGTH = 100;
    private static final int MAX_PHONE_LENGTH = 20;
    private static final String INVALID_STATUS_MESSAGE = "status 仅接受整数 0 或 1";

    private final UserService userService;
    private final PasswordPolicy passwordPolicy;
    private final PermissionService permissions;

    public UserController(UserService userService, PasswordPolicy passwordPolicy, PermissionService permissions) {
        this.userService = userService;
        this.passwordPolicy = passwordPolicy;
        this.permissions = permissions;
    }

    // ── 用户查询 ─────────────────────────────────────────────────────────────────

    /**
     * 获取用户列表。
     * admin 返回所有用户；leader 返回自己团队的用户；normal 返回自己。
     */
    @RequestMapping(value = "/users", method = RequestMethod.GET)
    public HashMap<String, Object> getUsers(HttpServletRequest request) {
        User caller = permissions.getCurrentUser(request);
        if (caller == null) return ApiResponse.unauthorized("未登录");

        List<User> users;
        if (UserService.PRIVILEGE_ADMIN.equals(caller.getPrivilege())) {
            users = userService.getAllUsers();
        } else if (UserService.PRIVILEGE_LEADER.equals(caller.getPrivilege())) {
            users = userService.getUsersByTeamId(caller.getTeamId());
        } else {
            users = List.of(caller);
        }
        return ApiResponse.success(directoryEntries(users));
    }

    /**
     * 获取尚未入队的队长候选，仅返回账号标识和名称。
     */
    @RequestMapping(value = "/users/no-team", method = RequestMethod.GET)
    public HashMap<String, Object> getTeamLeaderOptions(HttpServletRequest request) {
        return readForAdministrator(request, userService::getUserOptionsWithoutTeam);
    }

    @RequestMapping(value = "/users/enabled-options", method = RequestMethod.GET)
    public HashMap<String, Object> getEnabledUserOptions(HttpServletRequest request) {
        return readForAdministrator(request, userService::getEnabledUserOptions);
    }

    private HashMap<String, Object> readForAdministrator(HttpServletRequest request, Supplier<?> lookup) {
        User caller = permissions.getCurrentUser(request);
        if (caller == null) return ApiResponse.unauthorized("未登录");
        if (!UserService.PRIVILEGE_ADMIN.equals(caller.getPrivilege())) {
            return ApiResponse.forbidden("无权访问");
        }
        return ApiResponse.success(lookup.get());
    }

    // ── 用户创建 ─────────────────────────────────────────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static final class CreateUserRequest {
        public String userName;
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        public String password;
        public String privilege;
        public String teamId;
        public Object status;
        public String email;
        public String phone;
        public String remark;
    }

    @RequestMapping(value = "/users", method = RequestMethod.POST)
    public HashMap<String, Object> addUser(HttpServletRequest request, @RequestBody CreateUserRequest input) {
        User caller = permissions.getCurrentUser(request);
        if (caller == null) return ApiResponse.unauthorized("未登录");
        if (input == null) return ApiResponse.badRequest("user参数不能为空");

        String targetName = input.userName;
        if (targetName == null || targetName.isBlank()) {
            return ApiResponse.badRequest("用户名不能为空");
        }
        targetName = targetName.trim();
        if (targetName.length() > MAX_USERNAME_LENGTH) {
            return ApiResponse.badRequest("用户名不能超过 " + MAX_USERNAME_LENGTH + " 个字符");
        }
        if (input.password == null || input.password.isBlank()) {
            return ApiResponse.badRequest("密码不能为空");
        }
        try {
            passwordPolicy.validate(input.password);
        } catch (IllegalArgumentException e) {
            return ApiResponse.badRequest(e.getMessage());
        }
        if (exceeds(input.email, MAX_EMAIL_LENGTH)) {
            return ApiResponse.badRequest("邮箱不能超过 " + MAX_EMAIL_LENGTH + " 个字符");
        }
        if (exceeds(input.phone, MAX_PHONE_LENGTH)) {
            return ApiResponse.badRequest("手机号不能超过 " + MAX_PHONE_LENGTH + " 个字符");
        }
        if (isInvalidStatus(input.status)) return ApiResponse.badRequest(INVALID_STATUS_MESSAGE);

        // 确定目标角色
        String targetPrivilege = normalizePrivilege(input.privilege);
        String targetTeamId = normalizeNullableId(input.teamId);

        // 权限校验
        try {
            userService.checkCreatePermission(caller, targetPrivilege, targetTeamId);
        } catch (SecurityException e) {
            return ApiResponse.forbidden(e.getMessage());
        }

        if (userService.isUserNameTaken(targetName)) {
            return ApiResponse.badRequest("用户名已存在");
        }

        User user = new User();
        user.setUserId(UUID.randomUUID().toString());
        user.setUserName(targetName);
        user.setPrivilege(targetPrivilege);
        user.setTeamId(targetTeamId);
        user.setPassword(PasswordUtil.hash(input.password));
        user.setStatus(normalizeStatus((Integer) input.status, 1));
        user.setEmail(input.email);
        user.setPhone(input.phone);
        user.setRemark(input.remark);
        user.setLoginCount(0);
        user.setPasswordChangeRequired(1);

        return userService.addUser(user) ? ApiResponse.success() : ApiResponse.error("创建用户失败");
    }

    // ── 用户更新 ─────────────────────────────────────────────────────────────────

    /**
     * 更新用户信息。
     * admin 可更新任意非 admin 用户；leader 只能更新自己团队内的 normal 用户。
     * userId 和 accountRevision 必填；password 不为空时使用带盐 PBKDF2 存储。
     */
    @RequestMapping(value = "/users/update", method = RequestMethod.POST)
    public HashMap<String, Object> updateUser(HttpServletRequest request,
                                               @RequestBody HashMap<String, Object> params) {
        User caller = permissions.getCurrentUser(request);
        if (caller == null) return ApiResponse.unauthorized("未登录");
        if (params == null) return ApiResponse.badRequest("params不能为空");

        String userId = getString(params, "userId");
        if (userId == null) return ApiResponse.badRequest("userId不能为空");

        User target = userService.getUserById(userId);
        if (target == null) return ApiResponse.notFound("用户不存在");
        boolean targetIsBuiltInAdmin = isBuiltInAdmin(target);
        if (targetIsBuiltInAdmin && !UserService.PRIVILEGE_ADMIN.equals(caller.getPrivilege())) {
            return ApiResponse.forbidden("无权修改admin用户");
        }
        boolean hasTeamId = params.containsKey("teamId");
        String newTeamId = normalizeNullableId(getString(params, "teamId"));
        boolean changingTeam = hasTeamId && !Objects.equals(newTeamId, normalizeNullableId(target.getTeamId()));

        // 权限检查：leader 只能改自己团队的 normal 用户
        if (UserService.PRIVILEGE_LEADER.equals(caller.getPrivilege())) {
            if (!UserService.PRIVILEGE_NORMAL.equals(target.getPrivilege())) {
                return ApiResponse.forbidden("队长只能修改普通用户");
            }
            if (!sameTeam(caller, target)) {
                return ApiResponse.forbidden("只能修改本团队成员");
            }
            if (changingTeam) {
                return ApiResponse.forbidden("成员团队调动仅限管理员操作");
            }
        } else if (!UserService.PRIVILEGE_ADMIN.equals(caller.getPrivilege())) {
            return ApiResponse.forbidden("无权修改用户");
        }

        Object revision = params.get("accountRevision");
        long expectedRevision = revision instanceof Integer || revision instanceof Long
                ? ((Number) revision).longValue() : -1;
        if (expectedRevision < 0) {
            return ApiResponse.badRequest("请提交有效的 accountRevision（非负整数）");
        }
        if (expectedRevision != target.getAccountRevision()) {
            return ApiResponse.conflict("账号信息已变化，请核对最新资料后重新打开编辑");
        }
        Object status = params.get("status");
        if (isInvalidStatus(status)) return ApiResponse.badRequest(INVALID_STATUS_MESSAGE);

        // 字段更新
        String newName = getString(params, "userName");
        if (newName != null && !newName.equals(target.getUserName())) {
            if (newName.length() > MAX_USERNAME_LENGTH) {
                return ApiResponse.badRequest("用户名不能超过 " + MAX_USERNAME_LENGTH + " 个字符");
            }
            if (userService.isUserNameTaken(newName)) return ApiResponse.badRequest("用户名已存在");
            target.setUserName(newName);
        }

        String newPwd = getRawString(params, "password");
        if (newPwd != null && !newPwd.isEmpty()) {
            try {
                passwordPolicy.validate(newPwd);
            } catch (IllegalArgumentException e) {
                return ApiResponse.badRequest(e.getMessage());
            }
            target.setPassword(PasswordUtil.hash(newPwd));
            target.setPasswordChangeRequired(1);
        }

        String newPrivilege = getString(params, "privilege");
        if (newPrivilege != null && UserService.PRIVILEGE_ADMIN.equals(caller.getPrivilege())) {
            String normalizedPrivilege = normalizePrivilege(newPrivilege);
            if (targetIsBuiltInAdmin && !normalizedPrivilege.equals(target.getPrivilege())) {
                return ApiResponse.forbidden("admin用户为系统内置账户，禁止修改角色");
            }
            target.setPrivilege(normalizedPrivilege);
        }

        if (status instanceof Integer nextStatus) {
            if (targetIsBuiltInAdmin && nextStatus == 0) {
                return ApiResponse.forbidden("admin用户为系统内置账户，禁止禁用");
            }
            target.setStatus(nextStatus);
        } else if (targetIsBuiltInAdmin) {
            target.setStatus(1);
        }

        if (hasTeamId) {
            if (targetIsBuiltInAdmin && changingTeam) {
                return ApiResponse.forbidden("admin用户为系统内置账户，禁止修改所属团队");
            }
            target.setTeamId(newTeamId);
        }

        String remark = getString(params, "remark");
        if (params.containsKey("remark")) target.setRemark(remark);

        boolean ok = userService.updateUser(target);
        if (ok) return ApiResponse.success();
        return ApiResponse.conflict(changingTeam
                ? "账号信息已变化或仍担任队长，请刷新账号；若仍是队长，请先交接"
                : "账号信息已变化，请刷新后重试");
    }

    /**
     * 重置用户密码（管理员）。
     * admin 可重置任意非 admin 用户密码；leader 只能重置本团队 normal 用户密码。
     */
    @RequestMapping(value = "/users/reset-password", method = RequestMethod.POST)
    public HashMap<String, Object> resetPassword(HttpServletRequest request,
                                                   @RequestBody HashMap<String, Object> params) {
        User caller = permissions.getCurrentUser(request);
        if (caller == null) return ApiResponse.unauthorized("未登录");
        if (params == null) return ApiResponse.badRequest("params不能为空");

        String userId = getString(params, "userId");
        if (userId == null) return ApiResponse.badRequest("userId不能为空");

        String newPassword = getRawString(params, "newPassword");
        if (newPassword == null || newPassword.isEmpty()) return ApiResponse.badRequest("新密码不能为空");
        try {
            passwordPolicy.validate(newPassword);
        } catch (IllegalArgumentException e) {
            return ApiResponse.badRequest(e.getMessage());
        }

        User target = userService.getUserById(userId);
        if (target == null) return ApiResponse.notFound("用户不存在");
        if (isBuiltInAdmin(target) && !UserService.PRIVILEGE_ADMIN.equals(caller.getPrivilege())) {
            return ApiResponse.forbidden("无权重置admin密码");
        }

        if (UserService.PRIVILEGE_LEADER.equals(caller.getPrivilege())) {
            if (!UserService.PRIVILEGE_NORMAL.equals(target.getPrivilege())) {
                return ApiResponse.forbidden("队长只能重置普通用户密码");
            }
            if (!sameTeam(caller, target)) {
                return ApiResponse.forbidden("只能重置本团队成员密码");
            }
        } else if (!UserService.PRIVILEGE_ADMIN.equals(caller.getPrivilege())) {
            return ApiResponse.forbidden("无权重置密码");
        }

        target.setPassword(PasswordUtil.hash(newPassword));
        target.setPasswordChangeRequired(1);
        boolean ok = userService.updateUser(target);
        return ok ? ApiResponse.success() : ApiResponse.conflict("账号信息已变化，请刷新后重试");
    }

    // ── 用户删除 ─────────────────────────────────────────────────────────────────

    @RequestMapping(value = "/users/delete", method = RequestMethod.POST)
    public HashMap<String, Object> deleteUser(HttpServletRequest request,
                                               @RequestBody HashMap<String, Object> params) {
        User caller = permissions.getCurrentUser(request);
        if (caller == null) return ApiResponse.unauthorized("未登录");
        if (params == null) return ApiResponse.badRequest("params不能为空");

        String userId = getString(params, "id");
        if (userId == null) return ApiResponse.badRequest("id不能为空");

        User target = userService.getUserById(userId);
        if (target == null) return ApiResponse.notFound("用户不存在");
        if (isBuiltInAdmin(target)) return ApiResponse.forbidden("admin用户为系统内置账户，禁止删除");

        try {
            userService.checkDeletePermission(caller, target);
        } catch (SecurityException e) {
            return ApiResponse.forbidden(e.getMessage());
        }

        boolean ok = userService.deleteUser(target);
        return ok ? ApiResponse.success() : ApiResponse.conflict("账号已变化，或仍负责项目或团队；请刷新后检查归属并先完成交接");
    }

    // ── 私有工具 ─────────────────────────────────────────────────────────────────

    private List<Map<String, Object>> directoryEntries(List<User> users) {
        if (users == null) return List.of();
        return users.stream().filter(Objects::nonNull).map(user -> {
            var row = UserViews.profile(user);
            row.put("accountRevision", user.getAccountRevision());
            return row;
        }).toList();
    }

    private String getString(HashMap<String, Object> params, String key) {
        String value = getRawString(params, key);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String getRawString(HashMap<String, Object> params, String key) {
        Object val = params.get(key);
        return val == null ? null : val.toString();
    }

    private boolean exceeds(String value, int maxLength) {
        return value != null && value.length() > maxLength;
    }

    private static boolean isInvalidStatus(Object status) {
        return status != null && (!(status instanceof Integer value) || !isValidStatus(value));
    }

    private String normalizeNullableId(String value) {
        if (value == null || value.isBlank()) return null;
        return value.trim();
    }

    private boolean sameTeam(User caller, User target) {
        if (caller == null || target == null) return false;
        String callerTeamId = caller.getTeamId();
        return callerTeamId != null && !callerTeamId.isBlank() && callerTeamId.equals(target.getTeamId());
    }
}
