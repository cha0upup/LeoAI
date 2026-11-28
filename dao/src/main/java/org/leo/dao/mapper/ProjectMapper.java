package org.leo.dao.mapper;

import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.leo.core.entity.Agent;
import org.leo.core.entity.Project;
import org.leo.core.entity.ProjectListItem;

import java.util.List;

@Mapper
public interface ProjectMapper {

    String VISIBLE_PROJECT_FILTER = """
            <if test="!admin">
                AND (p.permission = 'public' OR p.owner_user_id = #{userId}
                     OR (p.permission = 'team' AND p.team_id = #{teamId}))
            </if>
            """;

    @Select("""
            <script>
            SELECT p.*, (SELECT COUNT(*) FROM project_agents pa WHERE pa.project_id = p.project_id) AS entry_node_count
            FROM projects p
            <where>
            """ + VISIBLE_PROJECT_FILTER + """
            </where>
            ORDER BY p.status ASC, p.update_time DESC, p.project_name COLLATE NOCASE ASC
            </script>
            """)
    @ConstructorArgs({
            @Arg(column = "project_id", javaType = String.class, id = true),
            @Arg(column = "entry_node_count", javaType = int.class),
            @Arg(javaType = Project.class, resultMap = "projectRow")
    })
    List<ProjectListItem> findVisibleProjectCandidates(@Param("userId") String userId,
                                                        @Param("teamId") String teamId,
                                                        @Param("admin") boolean admin);

    @Select("SELECT * FROM projects WHERE project_id = #{projectId}")
    @Results(id = "projectRow", value = @Result(column = "project_id", property = "projectId", id = true))
    Project findProjectById(@Param("projectId") String projectId);

    @Insert("INSERT INTO projects (project_id, project_name, project_code, description, status, owner_user_id, team_id, permission, create_time, update_time) " +
            "VALUES (#{projectId}, #{projectName}, #{projectCode}, #{description}, #{status}, #{ownerUserId}, #{teamId}, #{permission}, #{createTime}, #{updateTime})")
    boolean insertProject(Project project);

    @Select(value = """
            UPDATE projects SET project_name = #{patch.projectName}, project_code = #{patch.projectCode},
                description = #{patch.description}, team_id = #{patch.teamId}, permission = #{patch.permission},
                status = COALESCE(#{patch.status}, status), update_time = #{patch.updateTime}
            WHERE project_id = #{expected.projectId} AND owner_user_id IS #{expected.ownerUserId}
              AND project_name IS #{expected.projectName} AND project_code IS #{expected.projectCode}
              AND description IS #{expected.description} AND team_id IS #{expected.teamId}
              AND permission IS #{expected.permission}
              AND (#{patch.status} IS NULL OR status IS #{expected.status})
            RETURNING *
            """, affectData = true)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    Project updateProject(@Param("patch") Project patch, @Param("expected") Project expected);

    @Select(value = """
            UPDATE projects SET status = #{status}, update_time = #{updatedAt}
            WHERE project_id = #{projectId} AND owner_user_id = #{ownerUserId}
            RETURNING *
            """, affectData = true)
    @Options(flushCache = Options.FlushCachePolicy.TRUE, useCache = false)
    Project updateProjectStatus(@Param("projectId") String projectId,
                                @Param("ownerUserId") String ownerUserId,
                                @Param("status") String status,
                                @Param("updatedAt") String updatedAt);

    @Update("""
            UPDATE projects SET owner_user_id = #{newOwnerId}, update_time = #{updatedAt}
            WHERE project_id = #{projectId} AND owner_user_id = #{currentOwnerId}
              AND EXISTS (SELECT 1 FROM users WHERE user_id = #{newOwnerId} AND status = 1)
            """)
    boolean transferOwner(@Param("projectId") String projectId,
                          @Param("currentOwnerId") String currentOwnerId,
                          @Param("newOwnerId") String newOwnerId,
                          @Param("updatedAt") String updatedAt);

    @Delete("DELETE FROM project_agents WHERE project_id=#{projectId}")
    int deleteAgentRelations(@Param("projectId") String projectId);

    @Delete("DELETE FROM projects WHERE project_id=#{projectId} AND owner_user_id=#{ownerUserId}")
    int deleteProject(@Param("projectId") String projectId, @Param("ownerUserId") String ownerUserId);

    /** Omitted metadata keeps its existing value; an unchanged relation does not count as a write. */
    @Insert("""
            INSERT INTO project_agents (project_id, agent_id, alias, tags, sort_order, added_by_user_id, create_time)
            SELECT #{projectId}, value, #{alias}, #{tags}, 0, #{addedByUserId}, #{createTime}
            FROM json_each(#{agentIdsJson})
            WHERE true /* Disambiguate SQLite's ON CONFLICT from a join clause. */
            ON CONFLICT(project_id, agent_id) DO UPDATE SET
                alias=COALESCE(excluded.alias, project_agents.alias),
                tags=COALESCE(excluded.tags, project_agents.tags)
            WHERE (excluded.alias IS NOT NULL AND project_agents.alias IS NOT excluded.alias)
               OR (excluded.tags IS NOT NULL AND project_agents.tags IS NOT excluded.tags)
            """)
    int attachAgents(@Param("projectId") String projectId,
                     @Param("agentIdsJson") String agentIdsJson,
                     @Param("alias") String alias,
                     @Param("tags") String tags,
                     @Param("addedByUserId") String addedByUserId,
                     @Param("createTime") String createTime);

    @Delete("""
            DELETE FROM project_agents
            WHERE project_id = #{projectId}
              AND agent_id IN (SELECT value FROM json_each(#{agentIdsJson}))
            """)
    int detachAgents(@Param("projectId") String projectId,
                     @Param("agentIdsJson") String agentIdsJson);

    @Select("SELECT EXISTS (SELECT 1 FROM project_agents WHERE project_id=#{projectId} AND agent_id=#{agentId})")
    boolean existsAgentRelation(@Param("projectId") String projectId, @Param("agentId") String agentId);

    @Select("""
            <script>
            SELECT pp.agent_id AS entry_agent_id, p.*
            FROM project_agents pp INNER JOIN projects p ON p.project_id = pp.project_id
            WHERE pp.agent_id IN (SELECT value FROM json_each(#{entryAgentIdsJson}))
            """ + VISIBLE_PROJECT_FILTER + """
            ORDER BY p.status ASC, p.project_name COLLATE NOCASE ASC
            </script>
            """)
    @ConstructorArgs({
            @Arg(column = "entry_agent_id", javaType = String.class, id = true),
            @Arg(column = "project_id", javaType = String.class, id = true),
            @Arg(javaType = Project.class, resultMap = "projectRow")
    })
    List<MembershipRow> findVisibleMembershipsByEntryAgentIds(@Param("entryAgentIdsJson") String entryAgentIdsJson,
                                                              @Param("userId") String userId,
                                                              @Param("teamId") String teamId,
                                                              @Param("admin") boolean admin);

    // Both IDs are part of the MyBatis row key: each entry can have multiple projects and vice versa.
    record MembershipRow(String entryAgentId, String projectId, Project project) {}

    @Select("SELECT p.* FROM agents p INNER JOIN project_agents pp ON pp.agent_id=p.agent_id " +
            "WHERE pp.project_id=#{projectId} AND p.parent_agent_id='root' " +
            "ORDER BY pp.sort_order ASC, p.update_time DESC, p.agent_name COLLATE NOCASE ASC")
    List<Agent> findProjectRootAgents(@Param("projectId") String projectId);

    @Select("SELECT p.* FROM agents p WHERE p.parent_agent_id='root' " +
            "AND NOT EXISTS (SELECT 1 FROM project_agents pp WHERE pp.agent_id=p.agent_id) " +
            "ORDER BY p.update_time DESC, p.agent_name COLLATE NOCASE ASC")
    List<Agent> findUnassignedRootAgents();
}
