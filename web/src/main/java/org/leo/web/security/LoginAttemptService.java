package org.leo.web.security;

import org.leo.service.config.SystemConfigService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/** 按规范化后的用户名和来源 IP 记录登录失败，限制持续失败的登录尝试。 */
@Service
public class LoginAttemptService {

    private static final int DEFAULT_MAX_ATTEMPTS = 5;
    private static final int DEFAULT_LOCK_SECONDS = 300;
    private static final int MAX_TRACKED_KEYS = 10_000;
    private static final AttemptState NO_FAILURES = new AttemptState(0, 0L);

    private final SystemConfigService configService;
    private final LongSupplier nowMillis;
    private final ConcurrentHashMap<String, AttemptState> attempts = new ConcurrentHashMap<>();

    @Autowired
    public LoginAttemptService(SystemConfigService configService) {
        this(configService, System::currentTimeMillis);
    }

    LoginAttemptService(SystemConfigService configService, LongSupplier nowMillis) {
        this.configService = configService;
        this.nowMillis = nowMillis;
    }

    public long retryAfterSeconds(String username, String remoteAddress) {
        String key = key(username, remoteAddress);
        AttemptState state = attempts.get(key);
        if (state == null || !state.hasLock()) return 0L;
        long now = nowMillis.getAsLong();
        if (state.hasExpiredAt(now)) {
            attempts.remove(key, state);
            return 0L;
        }
        long remainingMs = state.lockedUntilMillis - now;
        return Math.max(1L, (remainingMs + 999L) / 1000L);
    }

    public void recordFailure(String username, String remoteAddress) {
        if (attempts.size() >= MAX_TRACKED_KEYS) evictExpiredOrOne();
        int maxAttempts = configService.getInt("security.login.max.attempts", DEFAULT_MAX_ATTEMPTS, 1, 100);
        long lockSeconds = configService.getInt("security.login.lock.seconds",
                DEFAULT_LOCK_SECONDS, 1, 86_400);
        long now = nowMillis.getAsLong();
        attempts.compute(key(username, remoteAddress), (ignored, existing) -> {
            // 锁定到期后从头计数；尚未达到阈值的失败仍继续累加。
            AttemptState current = existing == null || existing.hasExpiredAt(now) ? NO_FAILURES : existing;
            int failures = current.failures + 1;
            long lockedUntilMillis = failures >= maxAttempts ? now + lockSeconds * 1000L : current.lockedUntilMillis;
            return new AttemptState(failures, lockedUntilMillis);
        });
    }

    public void recordSuccess(String username, String remoteAddress) {
        attempts.remove(key(username, remoteAddress));
    }

    private void evictExpiredOrOne() {
        long now = nowMillis.getAsLong();
        attempts.entrySet().removeIf(entry -> entry.getValue().hasExpiredAt(now));
        if (attempts.size() < MAX_TRACKED_KEYS) return;
        for (Map.Entry<String, AttemptState> entry : attempts.entrySet()) {
            attempts.remove(entry.getKey(), entry.getValue());
            break;
        }
    }

    private static String key(String username, String remoteAddress) {
        String user = username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
        String remote = remoteAddress == null || remoteAddress.isBlank() ? "unknown" : remoteAddress.trim();
        return user + '\n' + remote;
    }

    private record AttemptState(int failures, long lockedUntilMillis) {
        private boolean hasLock() {
            return lockedUntilMillis > 0L;
        }

        private boolean hasExpiredAt(long now) {
            return hasLock() && lockedUntilMillis <= now;
        }
    }
}
