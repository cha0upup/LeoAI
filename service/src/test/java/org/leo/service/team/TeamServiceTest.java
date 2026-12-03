package org.leo.service.team;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.leo.core.entity.Team;
import org.leo.dao.mapper.TeamMapper;
import org.leo.service.user.UserService;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TeamServiceTest {
    private final TeamMapper mapper = mock(TeamMapper.class);
    private final UserService users = mock(UserService.class);
    private final TeamService teams = new TeamService(mapper, users);

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "\t\u3000 ")
    void treatsBlankLookupValuesAsAbsent(String value) {
        assertNull(teams.getTeamById(value));
        assertFalse(teams.existsTeamById(value));
        assertNull(teams.getTeamByName(value));
        assertEquals(List.of(), teams.getTeamsByLeader(value));
        verifyNoInteractions(mapper);
    }

    @Test
    void trimsLookupValuesWithoutChangingCase() {
        Team team = new Team();
        when(mapper.findTeamById("Team-A")).thenReturn(team);
        when(mapper.existsTeamById("Team-A")).thenReturn(true);
        when(mapper.findTeamByName("Research Team")).thenReturn(team);
        when(mapper.findTeamsByLeaderId("Leader-A")).thenReturn(List.of(team));

        assertSame(team, teams.getTeamById(" Team-A "));
        assertTrue(teams.existsTeamById(" Team-A "));
        assertSame(team, teams.getTeamByName(" Research Team "));
        assertEquals(List.of(team), teams.getTeamsByLeader(" Leader-A "));
    }

    @Test
    void checksRequiredCreationFieldsBeforeLengthLimitsAndStorage() {
        Team team = new Team();
        assertValidationError("leaderId不能为空", () -> teams.createWithLeader(team));

        team.setLeaderId("x".repeat(51));
        team.setTeamName("\t\u3000 ");
        assertValidationError("teamName不能为空", () -> teams.createWithLeader(team));

        team.setTeamName("Team A");
        assertValidationError("leaderId长度超出限制", () -> teams.createWithLeader(team));
        assertValidationError("id不能为空", () -> teams.deleteWithMembers(" "));
        verifyNoInteractions(mapper, users);
    }

    @Test
    void stopsBeforeWritingWhenTheTeamToUpdateOrDeleteIsMissing() {
        Team patch = new Team();
        patch.setTeamId(" Team-A ");
        patch.setLeaderId("other-leader");

        var updateError = assertThrows(TeamOperationException.class, () -> teams.updateTeam(patch));
        var deleteError = assertThrows(TeamOperationException.class, () -> teams.deleteWithMembers(" Team-A "));

        assertEquals(TeamOperationException.Kind.NOT_FOUND, updateError.getKind());
        assertEquals(updateError.getKind(), deleteError.getKind());
        assertEquals("团队不存在", updateError.getMessage());
        assertEquals(updateError.getMessage(), deleteError.getMessage());
        verify(mapper, times(2)).findTeamById("Team-A");
        verifyNoMoreInteractions(mapper);
        verifyNoInteractions(users);
    }

    private static void assertValidationError(String message, Runnable action) {
        var error = assertThrows(TeamOperationException.class, action::run);
        assertEquals(TeamOperationException.Kind.VALIDATION, error.getKind());
        assertEquals(message, error.getMessage());
    }
}
