package org.leo.service.user;

import org.leo.core.entity.User;
import org.leo.core.entity.UserOption;
import org.leo.dao.mapper.UserMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 用户管理服务。
 *
 * <p>角色体系：admin（管理员）、leader（团队队长）、normal（普通用户）。
 * <ul>
 *   <li>admin  — 可管理所有用户与团队</li>
 *   <li>leader — 只能在自己的团队内创建普通用户</li>
 *   <li>normal — 无用户管理权限</li>
 * </ul>
 */
@Service
public class UserService {

    public static final String PRIVILEGE_ADMIN  = "admin";
    public static final String PRIVILEGE_LEADER = "leader";
    public static final String PRIVILEGE_NORMAL = "normal";

    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final UserMapper userMapper;

    public UserService(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    // ── 查询 ─────────────────────────────────────────────────────────────────────

    public User getUserById(String userId) {
        String id = normalizeLookupKey(userId);
        return id == null ? null : normalizeLoadedAccount(userMapper.findUserById(id));
    }

    public User getUserByName(String userName) {
        String name = normalizeLookupKey(userName);
        return name == null ? null : normalizeLoadedAccount(userMapper.findUserByUsername(name));
    }

    public boolean isUserNameTaken(String userName) {
        String name = normalizeLookupKey(userName);
        return name != null && userMapper.existsUserByUsername(name);
    }

    public List<User> getAllUsers() {
        return normalizeUserList(userMapper.getAllUsers());
    }

    public List<User> getUsersByTeamId(String teamId) {
        String id = normalizeLookupKey(teamId);
        return normalizeUserList(id == null ? null : userMapper.findUsersByTeamId(id));
    }

    public List<User> getUsersWithoutTeam() {
        List<User> users = userMapper.findUsersWithoutTeam();
        return users == null ? List.of() : users.stream().filter(Objects::nonNull)
                .map(UserService::normalizeLoadedAccount).toList();
    }

    public List<UserOption> getUserOptionsWithoutTeam() {
        return userMapper.findUserOptionsWithoutTeam();
    }

    public List<UserOption> getEnabledUserOptions() {
        return userMapper.findEnabledUserOptions();
    }

    // ── 写操作（不含权限校验，由调用方负责） ────────────────────────────────────

    public boolean addUser(User user) {
        if (user == null) throw new IllegalArgumentException("user不能为空");
        return userMapper.insertUser(user, now());
    }

    /** 按读取时的版本更新账号；版本不匹配或账号已删除时返回 false。 */
    public boolean updateUser(User user) {
        requireAccountId(user);
        String updatedAt = now();
        if (!userMapper.updateUserById(user, updatedAt)) return false;
        user.setAccountRevision(user.getAccountRevision() + 1);
        user.setUpdateTime(updatedAt);
        return true;
    }

    /** 只更新可编辑的个人资料字段，保留传入的账号快照。 */
    public User updateProfile(User verifiedUser, String email, String phone, String remark) {
        return userMapper.updateProfile(verifiedUser.getUserId(), verifiedUser.getAccountRevision(),
                email, phone, remark, now());
    }

    /** 仅删除调用方校验过的账号版本；仍负责项目或团队时拒绝删除。 */
    public boolean deleteUser(User checkedUser) {
        String accountId = requireAccountId(checkedUser);
        return userMapper.deleteUser(accountId, checkedUser.getAccountRevision());
    }

    /** Updates membership without rewriting unrelated account fields. */
    public void detachTeamMembers(String teamId) {
        if (teamId == null || teamId.isBlank()) throw new IllegalArgumentException("teamId不能为空");
        userMapper.detachTeamMembers(teamId.trim(), now());
    }

    /** 仅在已校验凭据仍有效时更新登录统计，并返回同一写入时刻的账号快照。 */
    public User recordSuccessfulLogin(String userId, String verifiedPasswordHash) {
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("userId不能为空");
        }
        return normalizeLoadedAccount(userMapper.recordSuccessfulLogin(userId.trim(), verifiedPasswordHash, now()));
    }

    // ── 权限校验 ─────────────────────────────────────────────────────────────────

    /**
     * 校验调用方是否有权限创建指定角色、指定团队的用户。
     *
     * @throws SecurityException 权限不足时抛出
     */
    public void checkCreatePermission(User caller, String targetPrivilege, String targetTeamId) {
        if (caller == null) throw new SecurityException("未登录");
        if (PRIVILEGE_ADMIN.equals(caller.getPrivilege())) return;
        if (PRIVILEGE_LEADER.equals(caller.getPrivilege())) {
            if (!PRIVILEGE_NORMAL.equals(targetPrivilege)) {
                throw new SecurityException("队长只能创建普通用户");
            }
            String leaderTeam = caller.getTeamId();
            if (leaderTeam == null || leaderTeam.isBlank()
                    || !leaderTeam.equals(targetTeamId)) {
                throw new SecurityException("队长只能在自己的团队内创建用户");
            }
            return;
        }
        throw new SecurityException("无权创建用户");
    }

    /**
     * 校验调用方是否有权限删除目标用户。
     *
     * @throws SecurityException 权限不足时抛出
     */
    public void checkDeletePermission(User caller, User target) {
        if (caller == null) throw new SecurityException("未登录");
        if (PRIVILEGE_ADMIN.equals(caller.getPrivilege())) return;
        if (PRIVILEGE_LEADER.equals(caller.getPrivilege())) {
            if (!PRIVILEGE_NORMAL.equals(target.getPrivilege())) {
                throw new SecurityException("队长只能删除普通用户");
            }
            String leaderTeam = caller.getTeamId();
            if (leaderTeam == null || !leaderTeam.equals(target.getTeamId())) {
                throw new SecurityException("队长只能删除自己团队内的用户");
            }
            return;
        }
        throw new SecurityException("无权删除用户");
    }

    // ── 私有工具 ─────────────────────────────────────────────────────────────────

    private static String normalizeLookupKey(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String requireAccountId(User user) {
        String accountId = user == null ? null : user.getUserId();
        if (accountId == null || accountId.isBlank()) {
            throw new IllegalArgumentException("userId不能为空");
        }
        return accountId;
    }

    private static List<User> normalizeUserList(List<User> users) {
        if (users == null) return new ArrayList<>();
        for (User user : users) normalizeLoadedAccount(user);
        return users;
    }

    private static User normalizeLoadedAccount(User user) {
        if (user == null) return null;
        user.setPrivilege(UserAccountPolicy.normalizePrivilege(user.getPrivilege()));
        if (user.getPasswordChangeRequired() == null) {
            user.setPasswordChangeRequired(0);
        }
        return user;
    }

    private static String now() {
        return LocalDateTime.now().format(DATE_FORMAT);
    }
}
