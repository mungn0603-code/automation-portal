package com.team1.portal.global.seed;

import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CourseSeedServiceTest {
    // T014(시드 이력 입력 부분; 처리 API 흐름은 별도): 취소자만 관리자로 바꾸고 완료·취소·재완료 세 행의 처리자·시각·메모·연결을 보존
    // 담당자가 완료 → 리더가 완료 취소 → 담당자가 다시 완료 - 기록이 3건 쌓이고 삭제되는 기록 없음
    @Test
    void T014_importsAllThreeActionsWithOnlyCancellationActorRemapped() {
        var users = mock(UserRepository.class);
        var jdbc = mock(JdbcTemplate.class);
        var service = new CourseSeedService(null, null, null, users, null, null, null,
                jdbc, JsonMapper.builder().build());
        var assignee = new User("user09@example.com", "문자람", UserStatus.ACTIVE, null);
        var admin = new User("admin01@example.com", "여도담", UserStatus.ACTIVE, null);
        ReflectionTestUtils.setField(assignee, "id", 9L);
        ReflectionTestUtils.setField(admin, "id", 1L);
        when(users.findByEmail("user09@example.com")).thenReturn(Optional.of(assignee));
        when(users.findByEmail("admin01@example.com")).thenReturn(Optional.of(admin));
        when(jdbc.queryForObject(anyString(), eq(Boolean.class), any(Object.class))).thenReturn(false);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object.class), any(Object.class), any(Object.class)))
                .thenReturn(10L);
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object.class))).thenReturn(21L);
        when(jdbc.queryForObject(anyString(), eq(String.class), any(Object.class)))
                .thenAnswer(call -> ((Object[]) call.getRawArguments()[2])[0].equals(1L) ? "ADMIN" : "ASSIGNEE");
        List<List<Object>> inserts = new ArrayList<>();
        List<String> states = new ArrayList<>();
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(call -> {
            String sql = call.getArgument(0);
            Object[] values = (Object[]) call.getRawArguments()[1];
            if (sql.contains("INSERT INTO task_action_logs")) {
                inserts.add(new ArrayList<>(java.util.Arrays.asList(values)));
            } else if (sql.startsWith("UPDATE tasks SET status")) {
                states.add((String) values[0]);
            }
            return 1;
        });
        var logs = CourseSeedCsv.logs().stream().filter(row -> row.courseKey().equals("C-0017~1")
                && row.templateKey().equals("T1-15")).toList();

        var result = service.apply(List.of(), List.of(), logs);

        assertEquals(3, result.importedLogs());
        assertEquals(List.of("DONE", "TODO", "DONE"), states);
        assertEquals(List.of(9L, 1L, 9L), inserts.stream().map(values -> values.get(1)).toList());
        assertEquals(List.of("ASSIGNEE", "ADMIN", "ASSIGNEE"),
                inserts.stream().map(values -> values.get(2)).toList());
        assertEquals(21L, inserts.get(1).get(3));
        for (int i = 0; i < logs.size(); i++) {
            assertEquals(logs.get(i).memo(), inserts.get(i).get(5));
            assertEquals(java.sql.Timestamp.from(logs.get(i).at().toInstant()), inserts.get(i).get(8));
        }
        assertEquals(1, result.warnings().size());
        assertTrue(result.warnings().getFirst().contains("user09@example.com → admin01@example.com"));
    }

    // 승인한 특정 취소 1건 외에는 어떤 처리자도 바꾸지 않음
    @Test
    void remapsOnlyTheApprovedOriginalCancellation() {
        var logs = CourseSeedCsv.logs();
        assertEquals(1, logs.stream()
                .filter(row -> !row.actor().equals(CourseSeedService.actorEmail(row))).count());
        assertTrue(logs.stream().filter(row -> !row.action().equals("CANCEL_COMPLETION"))
                .allMatch(row -> row.actor().equals(CourseSeedService.actorEmail(row))));
    }
}
