package org.leo.service.team;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.leo.ai.tools.platform.TeamTools;
import org.leo.ai.tools.platform.UserTools;
import org.leo.core.entity.Team;
import org.leo.core.entity.User;
import org.leo.core.entity.UserOption;
import org.leo.dao.mapper.TeamMapper;
import org.leo.dao.mapper.UserMapper;
import org.leo.service.agentnode.AgentService;
import org.leo.service.user.PasswordPolicy;
import org.leo.service.user.UserService;
import org.leo.service.user.UserViews;
import org.leo.web.config.GlobalExceptionHandler;
import org.leo.web.controller.platform.admin.TeamController;
import org.leo.web.controller.platform.admin.UserController;
import org.leo.web.security.PermissionService;
import org.leo.web.testing.SqliteTestDatabase;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TeamManagementIntegrationTest {
    @TempDir Path directory;
    private AnnotationConfigApplicationContext context;
    private JdbcTemplate jdbc;
    private TeamService teams;
    private UserService users;
    private TeamTools tools;

    @BeforeEach
    void setUp() throws Exception {
        var source = SqliteTestDatabase.create(directory.resolve("teams.db"));
        jdbc = new JdbcTemplate(source);
        var factory = new SqlSessionFactoryBean();
        factory.setDataSource(source);
        var mybatis = new org.apache.ibatis.session.Configuration();
        mybatis.setMapUnderscoreToCamelCase(true);
        mybatis.addMapper(TeamMapper.class);
        mybatis.addMapper(UserMapper.class);
        factory.setConfiguration(mybatis);
        var template = new SqlSessionTemplate(factory.getObject());
        context = new AnnotationConfigApplicationContext();
        context.register(Transactions.class);
        context.registerBean(DataSourceTransactionManager.class, () -> new DataSourceTransactionManager(source));
        context.registerBean(TeamMapper.class, () -> template.getMapper(TeamMapper.class));
        context.registerBean(UserMapper.class, () -> template.getMapper(UserMapper.class));
        context.register(TeamService.class, UserService.class, TeamTools.class);
        context.refresh();
        teams = context.getBean(TeamService.class);
        users = context.getBean(UserService.class);
        tools = context.getBean(TeamTools.class);
    }

    @AfterEach
    void close() { if (context != null) context.close(); }

    @ParameterizedTest
    @CsvSource({"false,normal", "true,admin"})
    void creationAssignsTheLeaderAndKeepsAdministratorPrivileges(boolean ai, String privilege) {
        seedUser("leader", privilege, null);
        if (ai) {
            assertEquals(Map.of("status", "created", "success", true, "teamId", "team", "teamName", "research"),
                    tools.addTeam(" team ", " research ", " leader ", null, null, null));
        } else {
            teams.createWithLeader(team(" team ", " research ", " leader "));
        }

        assertEquals("research", teams.getTeamById("team").getTeamName());
        User leader = users.getUserById("leader");
        assertEquals("team", leader.getTeamId());
        assertEquals(privilege.equals("admin") ? "admin" : "leader", leader.getPrivilege());
    }

    @Test
    void creationWithoutATeamIdUsesTheSameGeneratedIdForTheTeamAndItsLeader() throws Exception {
        seedMembership();
        seedUser("candidate", "normal", null);

        teamHttp().perform(post("/platform/admin/teams").session(teamSession("admin"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"teamName":" Operations ","leaderId":"candidate"}
                                """))
                .andExpect(status().isOk());

        Team created = teams.getTeamByName("Operations");
        assertNotNull(created);
        String teamId = created.getTeamId();
        assertEquals(teamId, UUID.fromString(teamId).toString());
        assertEquals("candidate", created.getLeaderId());
        assertAccount("candidate", "leader", teamId);
    }

    @Test
    void failedCreationRollsBackTheLeadersMembershipAndRole() {
        seedUser("leader", "normal", null);
        jdbc.execute("CREATE TRIGGER reject_create BEFORE INSERT ON teams BEGIN SELECT RAISE(ABORT, 'fixture rejected'); END");

        assertThrows(RuntimeException.class, () -> teams.createWithLeader(team("team", "research", "leader")));

        assertNull(teams.getTeamById("team"));
        assertAccount("leader", "normal", null);
    }

    @Test
    void creatingATeamWithAnAlreadyAssignedCandidateReturnsConflictWithoutChangingMembership() throws Exception {
        seedMembership();

        teamHttp().perform(post("/platform/admin/teams").session(teamSession("admin"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"teamId":"new-team","teamName":"New team","leaderId":"member"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));

        assertNull(teams.getTeamById("new-team"));
        assertAccount("member", "normal", "team");
    }

    @ParameterizedTest
    @CsvSource({"false,system-admin,protected", "true,protected,系统管理员"})
    void protectedTeamsAreRejectedBeforeAnyMemberIsDetached(boolean ai, String id, String name) {
        seedTeam(id, name, "leader");

        assertThrows(RuntimeException.class, () -> delete(ai, id));

        assertNotNull(teams.getTeamById(id));
        assertAccount("leader", "leader", id);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deletionDetachesMembersAndDemotesOnlyLeaders(boolean ai) throws Exception {
        seedMembership();
        seedUser("unassigned", "normal", null);
        User staleMember = users.getUserById("member");
        if (ai) {
            var result = tools.deleteTeam(" team ");
            assertEquals("deleted", result.get("status"));
            assertEquals(true, result.get("success"));
        } else {
            teamHttp().perform(post("/platform/admin/teams/delete").session(teamSession("admin"))
                            .contentType(MediaType.APPLICATION_JSON).content("{\"id\":\" team \"}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        }

        assertNull(teams.getTeamById("team"));
        assertAccount("leader", "normal", null);
        assertAccount("member", "normal", null);
        assertAccount("admin", "admin", null);
        assertFalse(users.updateUser(staleMember));
        assertEquals(0L, users.getUserById("unassigned").getAccountRevision());
    }

    @Test
    void sharedProjectBlocksTeamDeletionWithoutChangingData() throws Exception {
        seedMembership();
        jdbc.update("""
                INSERT INTO projects (project_id, project_name, owner_user_id, team_id, permission,
                                      status, create_time, update_time)
                VALUES ('shared', 'Shared project', 'leader', 'team', 'team', 'archived', 'fixture', 'fixture')
                """);
        teamHttp().perform(post("/platform/admin/teams/delete").session(teamSession("admin"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"id\":\"team\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409));

        assertNotNull(teams.getTeamById("team"));
        assertAccount("leader", "leader", "team");
        assertAccount("member", "normal", "team");
        assertAccount("admin", "admin", "team");
        assertEquals(Map.of("team_id", "team", "permission", "team", "status", "archived"),
                jdbc.queryForMap("SELECT team_id, permission, status FROM projects WHERE project_id='shared'"));
    }

    @ParameterizedTest
    @CsvSource({"false,member", "true,team"})
    void failedDeletionRollsBackEveryMemberChange(boolean ai, String failurePoint) {
        seedMembership();
        jdbc.execute("member".equals(failurePoint)
                ? "CREATE TRIGGER skip_detach BEFORE UPDATE ON users WHEN OLD.user_id='member' BEGIN SELECT RAISE(IGNORE); END"
                : "CREATE TRIGGER reject_delete BEFORE DELETE ON teams BEGIN SELECT RAISE(ABORT, 'fixture rejected'); END");

        assertThrows(RuntimeException.class, () -> delete(ai, "team"));

        assertNotNull(teams.getTeamById("team"));
        assertAccount("leader", "leader", "team");
        assertAccount("member", "normal", "team");
        assertAccount("admin", "admin", "team");
    }

    @ParameterizedTest
    @CsvSource({"leader, normal, false", "leader, admin, false", "admin, normal, true"})
    void leaderReplacementPreservesPatchSemanticsAndToolResultFields(
            String previousPrivilege, String nextPrivilege, boolean alreadyMember) {
        seedMembership();
        jdbc.update("UPDATE users SET privilege=? WHERE user_id='leader'", previousPrivilege);
        seedUser("replacement", nextPrivilege, alreadyMember ? "team" : null);
        jdbc.update("UPDATE teams SET description='old', remark='old' WHERE team_id='team'");

        Map<String, Object> result = tools.updateTeam("team", " research ", " replacement ", " ", null, "");

        assertEquals(Map.of("status", "updated", "success", true, "teamId", "team", "teamName", "research"), result);
        Team updated = teams.getTeamById("team");
        assertEquals("replacement", updated.getLeaderId());
        assertEquals(1, updated.getStatus());
        assertNull(updated.getDescription());
        assertNull(updated.getRemark());
        assertAccount("leader", previousPrivilege.equals("admin") ? "admin" : "normal", "team");
        assertAccount("replacement", nextPrivilege.equals("admin") ? "admin" : "leader", "team");
    }

    @ParameterizedTest
    @ValueSource(strings = {" \t\u3000 ", " leader "})
    void blankNameAndUnchangedLeaderKeepExistingValues(String leaderId) {
        seedMembership();
        long revision = users.getUserById("leader").getAccountRevision();

        Team updated = teams.updateTeam(team("team", " \t\u3000 ", leaderId));

        assertEquals("research", updated.getTeamName());
        assertEquals("leader", updated.getLeaderId());
        assertEquals(revision, users.getUserById("leader").getAccountRevision());
    }

    @Test
    void teamNamesRejectOtherTeamsCaseInsensitivelyButAllowCaseOnlyRenames() {
        seedTeam("team", "Research", "leader");
        seedTeam("other", "Operations", "other-leader");
        seedUser("available", "normal", null);

        TeamOperationException duplicateCreate = assertThrows(TeamOperationException.class,
                () -> teams.createWithLeader(team("new", " RESEARCH ", "available")));
        assertEquals(TeamOperationException.Kind.VALIDATION, duplicateCreate.getKind());
        assertEquals("团队名已存在", duplicateCreate.getMessage());
        assertNull(teams.getTeamById("new"));
        assertAccount("available", "normal", null);

        TeamOperationException duplicateRename = assertThrows(TeamOperationException.class,
                () -> teams.updateTeam(team("team", " OPERATIONS ", null)));
        assertEquals(TeamOperationException.Kind.VALIDATION, duplicateRename.getKind());
        assertEquals("团队名已存在", duplicateRename.getMessage());
        assertEquals("Research", teams.getTeamById("team").getTeamName());

        assertEquals("RESEARCH", teams.updateTeam(team("team", " RESEARCH ", null)).getTeamName());
        Team renamed = teams.getTeamByName(" research ");
        assertEquals("team", renamed.getTeamId());
        assertEquals("RESEARCH", renamed.getTeamName());
        assertEquals("Operations", teams.getTeamById("other").getTeamName());
    }

    @Test
    void explicitTeamIdsAreTrimmedAndRemainCaseSensitive() {
        seedTeam("team", "Research", "leader");
        seedUser("available", "normal", null);

        TeamOperationException duplicate = assertThrows(TeamOperationException.class,
                () -> teams.createWithLeader(team(" team ", "Operations", "available")));
        assertEquals(TeamOperationException.Kind.VALIDATION, duplicate.getKind());
        assertEquals("teamId已存在", duplicate.getMessage());
        assertAccount("available", "normal", null);

        assertEquals("TEAM", teams.createWithLeader(team(" TEAM ", "Operations", "available")).getTeamId());
        assertEquals("Research", teams.getTeamById("team").getTeamName());
        assertAccount("available", "leader", "TEAM");
    }

    @Test
    void failedLeaderReplacementRollsBackBothRolesAndMemberships() {
        seedMembership();
        seedUser("replacement", "normal", null);
        jdbc.execute("CREATE TRIGGER reject_update BEFORE UPDATE ON teams BEGIN SELECT RAISE(ABORT, 'fixture rejected'); END");

        assertThrows(RuntimeException.class, () -> tools.updateTeam("team", null, "replacement", null, null, null));

        assertEquals("leader", teams.getTeamById("team").getLeaderId());
        assertAccount("leader", "leader", "team");
        assertAccount("replacement", "normal", null);
    }

    @ParameterizedTest
    @ValueSource(strings = {"admin", "leader", "normal", "unassigned"})
    void teamListingKeepsRoleAndMembershipBoundaries(String role) throws Exception {
        seedTeam("team", "research", "leader");
        seedTeam("other", "other", "someone-else");
        jdbc.update("UPDATE users SET user_name = 'Current leader name' WHERE user_id = 'leader'");
        String callerId = "leader";
        if (!role.equals("leader")) {
            callerId = "caller";
            boolean unassigned = role.equals("unassigned");
            seedUser(callerId, unassigned ? "normal" : role, unassigned ? null : "team");
        }

        var response = teamHttp().perform(get("/platform/admin/teams").session(teamSession(callerId)))
                .andExpect(status().isOk());
        switch (role) {
            case "admin" -> response.andExpect(jsonPath("$.data[*].teamId", containsInAnyOrder("other", "team")))
                    .andExpect(jsonPath("$.data[?(@.teamId == 'team')].leaderName", contains("Current leader name")))
                    .andExpect(jsonPath("$.data[?(@.teamId == 'other')].leaderName", contains("someone-else")));
            case "leader" -> response.andExpect(jsonPath("$.data[*].teamId", contains("team")))
                    .andExpect(jsonPath("$.data[0].leaderName").value("Current leader name"));
            case "normal" -> response.andExpect(jsonPath("$.data[*].teamId", contains("team")))
                    .andExpect(jsonPath("$.data[0].leaderName").doesNotExist());
            case "unassigned" -> response.andExpect(jsonPath("$.data").isEmpty());
            default -> throw new AssertionError(role);
        }
    }

    @Test
    void bulkUserListingsKeepAccountMetadataWithoutReadingPasswordHashes() {
        seedMembership();
        seedUser("unassigned", "normal", null);
        jdbc.update("""
                UPDATE users SET email='member@example.test', phone='123456789', status=0,
                    last_login_time='2026-10-01 00:00:00', login_count=3,
                    password_change_required=1, account_revision=4, remark='fixture-remark'
                WHERE user_id='member'
                """);

        List<User> all = users.getAllUsers();
        List<User> team = users.getUsersByTeamId("team");
        assertEquals(List.of("admin", "leader", "member", "unassigned"),
                all.stream().map(User::getUserId).sorted().toList());
        assertEquals(List.of("admin", "leader", "member"), team.stream().map(User::getUserId).sorted().toList());

        User stored = users.getUserById("member");
        assertEquals("fixture-hash", stored.getPassword());
        assertEquals("fixture-hash", users.getUserByName("member").getPassword());
        for (List<User> listing : List.of(all, team)) {
            for (User entry : listing) assertNull(entry.getPassword(), entry.getUserId());
            User member = listing.stream().filter(user -> "member".equals(user.getUserId())).findFirst().orElseThrow();
            assertEquals(UserViews.profile(stored), UserViews.profile(member));
            assertEquals(stored.getPasswordChangeRequired(), member.getPasswordChangeRequired());
            assertEquals(stored.getAccountRevision(), member.getAccountRevision());
        }
    }

    @Test
    void onlyNullTeamIdsAreListedAsUnassigned() {
        seedMembership();
        seedUser("unassigned", "normal", null);
        seedTeam("", "Empty ID", "empty-id");
        seedTeam(" \t\u3000 ", "Blank ID", "blank-id");
        seedTeam("\u00a0", "Non-breaking space ID", "nonbreaking-id");

        List<User> result = users.getUsersWithoutTeam();

        assertEquals(List.of("unassigned"), result.stream().map(User::getUserId).toList());
        for (User user : result) assertNull(user.getPassword(), user.getUserId());
        assertEquals(result.stream().map(user ->
                new UserOption(user.getUserId(), user.getUserName())).toList(),
                users.getUserOptionsWithoutTeam());
    }

    @Test
    void blankHistoricalTeamIdDoesNotMakeAnAccountEligibleAsTeamLeader() {
        seedMembership();
        seedTeam("", "Old team", "old-leader");
        seedUser("old-member", "normal", "");

        var createError = assertThrows(TeamOperationException.class,
                () -> teams.createWithLeader(team("new-team", "New team", "old-member")));
        assertEquals(TeamOperationException.Kind.CONFLICT, createError.getKind());
        var updateError = assertThrows(TeamOperationException.class,
                () -> teams.updateTeam(team("team", null, "old-member")));
        assertEquals(TeamOperationException.Kind.VALIDATION, updateError.getKind());
        assertNull(teams.getTeamById("new-team"));
        assertAccount("old-member", "normal", "");
    }

    @Test
    void enabledUserOptionsMatchTransferEligibilityAndSortByName() {
        seedTeam("team", "Research", "current-owner");
        seedUser("next-owner", "normal", null);
        seedUser("disabled", "normal", null);
        seedUser("unknown-status", "normal", null);
        jdbc.update("UPDATE users SET user_name = 'zeta' WHERE user_id = 'current-owner'");
        jdbc.update("UPDATE users SET user_name = 'Alpha' WHERE user_id = 'next-owner'");
        jdbc.update("UPDATE users SET status = 0 WHERE user_id = 'disabled'");
        jdbc.update("UPDATE users SET status = NULL WHERE user_id = 'unknown-status'");

        assertEquals(List.of(new UserOption("next-owner", "Alpha"), new UserOption("current-owner", "zeta")),
                users.getEnabledUserOptions());
    }

    @Test
    void accountCreationAndRenameRejectPaddedCaseInsensitiveDuplicateNames() {
        seedUser("original", "normal", null);
        seedUser("member", "normal", null);
        seedUser("fixture-admin", "admin", null);
        var policy = mock(PasswordPolicy.class);
        var controller = new UserController(users, policy, new PermissionService(mock(AgentService.class), users));
        var userTools = new UserTools(users, policy);
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute("user", users.getUserById("fixture-admin"));
        var input = new UserController.CreateUserRequest();
        input.userName = " ORIGINAL ";
        input.password = "fixture-password";

        var creation = controller.addUser(request, input);
        var rename = controller.updateUser(request, new HashMap<>(Map.of("userId", "member", "userName", " ORIGINAL ",
                "accountRevision", users.getUserById("member").getAccountRevision())));
        assertEquals(400, creation.get("code"));
        assertEquals("用户名已存在", creation.get("msg"));
        assertEquals(400, rename.get("code"));
        assertEquals("用户名已存在", rename.get("msg"));
        assertEquals("用户名已存在", assertThrows(IllegalArgumentException.class, () -> userTools.addUser(
                " ORIGINAL ", "fixture-password", null, null, null, null, null, null, null)).getMessage());
        assertEquals("用户名已存在", assertThrows(IllegalArgumentException.class, () -> userTools.updateUser(
                "member", " ORIGINAL ", null, null, null, null, null, null, null)).getMessage());
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class));
        assertEquals("member", users.getUserById("member").getUserName());
    }

    @Test
    void deletionRejectsATeamTransferAfterPermissionCheck() {
        seedMembership();
        seedTeam("other", "Other", "other-leader");
        var usersDuringDelete = spy(users);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            User member = users.getUserById("member");
            member.setTeamId("other");
            assertTrue(users.updateUser(member));
            return null;
        }).when(usersDuringDelete).checkDeletePermission(any(), any());
        var controller = new UserController(usersDuringDelete, mock(PasswordPolicy.class),
                new PermissionService(mock(AgentService.class), usersDuringDelete));
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute("user", users.getUserById("leader"));

        var result = controller.deleteUser(request, new HashMap<>(Map.of("id", "member")));

        assertEquals(409, result.get("code"));
        assertAccount("member", "normal", "other");
    }

    @Test
    void teamLeaderMustHandOffBeforeMovingToADifferentTeam() {
        seedMembership();
        seedTeam("other", "Other", "other-leader");
        var controller = new UserController(users, mock(PasswordPolicy.class),
                new PermissionService(mock(AgentService.class), users));
        var request = new MockHttpServletRequest();
        request.setSession(teamSession("admin"));
        var change = new HashMap<String, Object>(Map.of("userId", "leader", "teamId", "other", "remark", "moved",
                "accountRevision", users.getUserById("leader").getAccountRevision()));

        var rejected = controller.updateUser(request, change);
        assertEquals(409, rejected.get("code"));
        assertTrue(rejected.get("msg").toString().contains("请先交接"));
        assertAccount("leader", "leader", "team");
        assertNull(users.getUserById("leader").getRemark());
        assertEquals("leader", teams.getTeamById("team").getLeaderId());

        teams.updateTeam(team("team", null, "member"));
        change.put("accountRevision", users.getUserById("leader").getAccountRevision());
        assertEquals(200, controller.updateUser(request, change).get("code"));
        assertAccount("leader", "normal", "other");
        assertEquals("member", teams.getTeamById("team").getLeaderId());
    }

    @Test
    @SuppressWarnings("unchecked")
    void staleUserDirectoryDraftDoesNotOverwriteAnotherAdministratorChange() {
        seedMembership();
        var controller = new UserController(users, mock(PasswordPolicy.class),
                new PermissionService(mock(AgentService.class), users));
        var request = new MockHttpServletRequest();
        request.setSession(teamSession("admin"));
        var directory = (List<Map<String, Object>>) controller.getUsers(request).get("data");
        var memberRow = directory.stream().filter(row -> "member".equals(row.get("userId"))).findFirst().orElseThrow();
        Object revision = memberRow.get("accountRevision");
        assertNotNull(revision);
        assertFalse(memberRow.containsKey("password"));

        User newer = users.getUserById("member");
        newer.setStatus(0);
        assertTrue(users.updateUser(newer));
        var draft = new HashMap<String, Object>(Map.of("userId", "member", "status", 1, "accountRevision", revision));

        assertEquals(409, controller.updateUser(request, draft).get("code"));
        assertEquals(0, users.getUserById("member").getStatus());
        draft.put("accountRevision", newer.getAccountRevision());
        assertEquals(200, controller.updateUser(request, draft).get("code"));
        assertEquals(1, users.getUserById("member").getStatus());
    }

    @Test
    void anUnsuccessfulMemberWriteRollsBackThePreviousLeaderDemotion() {
        seedMembership();
        seedUser("replacement", "normal", null);
        jdbc.execute("CREATE TRIGGER skip_member BEFORE UPDATE ON users WHEN NEW.user_id='replacement' BEGIN SELECT RAISE(IGNORE); END");

        assertThrows(IllegalStateException.class, () -> tools.updateTeam("team", null, "replacement", null, null, null));

        assertEquals("leader", teams.getTeamById("team").getLeaderId());
        assertAccount("leader", "leader", "team");
        assertAccount("replacement", "normal", null);
    }

    private MockMvc teamHttp() {
        var controller = new TeamController(teams, new PermissionService(mock(AgentService.class), users));
        return MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private MockHttpSession teamSession(String userId) {
        var session = new MockHttpSession();
        session.setAttribute("user", users.getUserById(userId));
        return session;
    }

    private void delete(boolean ai, String id) {
        if (ai) tools.deleteTeam(id);
        else teams.deleteWithMembers(id);
    }

    private void seedMembership() {
        seedTeam("team", "research", "leader");
        seedUser("member", "normal", "team");
        seedUser("admin", "admin", "team");
    }

    private void seedTeam(String id, String name, String leader) {
        new TransactionTemplate(context.getBean(DataSourceTransactionManager.class)).executeWithoutResult(status -> {
            seedUser(leader, "leader", id);
            assertTrue(teams.addTeam(team(id, name, leader)));
        });
    }

    private Team team(String id, String name, String leader) {
        Team team = new Team();
        team.setTeamId(id);
        team.setTeamName(name);
        team.setLeaderId(leader);
        return team;
    }

    private void seedUser(String id, String privilege, String team) {
        jdbc.update("INSERT INTO users (user_id,user_name,password,privilege,team_id,create_time,update_time) VALUES (?,?,?,?,?,'fixture','fixture')",
                id, id, "fixture-hash", privilege, team);
    }

    private void assertAccount(String id, String privilege, String team) {
        User user = users.getUserById(id);
        assertEquals(privilege, user.getPrivilege());
        assertEquals(team, user.getTeamId());
    }

    @Configuration
    @EnableTransactionManagement
    static class Transactions {}
}
