package org.leo.dao.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** 持久化完成标记，避免初始化入口在账号变更后重新开放。 */
@Mapper
public interface SystemInitializationMapper {
    String COMPLETION_KEY = "system.initialization.completed";
    String NO_USERS_SQL = "NOT EXISTS (SELECT 1 FROM users)";

    @Select("SELECT " + NO_USERS_SQL
            + " AND NOT EXISTS (SELECT 1 FROM system_configs WHERE config_key = '" + COMPLETION_KEY + "')")
    boolean isInitializationRequired();

    /** 事务首条语句直接写入标记，利用唯一键处理并发初始化。 */
    @Insert("INSERT INTO system_configs (config_key, config_value, config_type, description, create_time, update_time)"
            + " SELECT '" + COMPLETION_KEY + "', 'true', 'boolean', '首次初始化完成', datetime('now'), datetime('now')"
            + " WHERE " + NO_USERS_SQL
            + " ON CONFLICT(config_key) DO NOTHING")
    int claimEmptyInstallation();
}
