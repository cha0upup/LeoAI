package org.leo.service.config;

import org.leo.dao.mapper.SystemConfigMapper;
import org.springframework.stereotype.Service;

@Service
public class SystemConfigService {

    private final SystemConfigMapper systemConfigMapper;

    public SystemConfigService(SystemConfigMapper systemConfigMapper) {
        this.systemConfigMapper = systemConfigMapper;
    }

    public String getString(String key, String defaultValue) {
        String normalizedKey = trimToNull(key);
        if (normalizedKey == null) return defaultValue;
        String value = trimToNull(systemConfigMapper.findValueByKey(normalizedKey));
        return value == null ? defaultValue : value;
    }

    /** 读取整数配置并限制取值范围；读取或解析失败时沿用默认值。 */
    public int getInt(String key, int defaultValue, int min, int max) {
        if (min > max || defaultValue < min || defaultValue > max) {
            throw new IllegalArgumentException("默认值必须在配置范围内");
        }
        try {
            String configured = getString(key, null);
            if (configured == null) return defaultValue;
            int value = Integer.parseInt(configured);
            return Math.max(min, Math.min(max, value));
        } catch (RuntimeException ignored) {
            return defaultValue;
        }
    }

    public void setString(String key, String value, String description) {
        String normalizedKey = trimToNull(key);
        if (normalizedKey == null) {
            throw new IllegalArgumentException("配置键不能为空");
        }
        // null 值仍以空字符串存储，读取时使用调用方指定的默认值。
        String storedValue = value == null ? "" : value.trim();
        int written = systemConfigMapper.upsert(normalizedKey, storedValue, "string", description);
        if (written != 1) {
            throw new IllegalStateException("配置写入失败");
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
