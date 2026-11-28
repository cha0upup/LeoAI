package org.leo.service.user;

import org.leo.core.entity.User;

import static org.leo.service.user.UserService.PRIVILEGE_ADMIN;
import static org.leo.service.user.UserService.PRIVILEGE_LEADER;
import static org.leo.service.user.UserService.PRIVILEGE_NORMAL;

/** Shared account-field conventions for web and AI administration. */
public final class UserAccountPolicy {

    private UserAccountPolicy() {
    }

    public static String normalizePrivilege(String privilege) {
        if (PRIVILEGE_ADMIN.equals(privilege)) return PRIVILEGE_ADMIN;
        if (PRIVILEGE_LEADER.equals(privilege)) return PRIVILEGE_LEADER;
        return PRIVILEGE_NORMAL;
    }

    public static boolean isValidStatus(int status) {
        return status == 0 || status == 1;
    }

    public static int normalizeStatus(Integer status, Integer fallback) {
        if (status == null) return fallback != null ? fallback : 1;
        if (!isValidStatus(status)) throw new IllegalArgumentException("status 仅接受整数 0 或 1");
        return status;
    }

    public static boolean isBuiltInAdmin(User user) {
        return user != null && ("admin".equals(user.getUserId()) || "admin".equals(user.getUserName()));
    }
}
