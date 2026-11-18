package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.repository.CourseHistoryRepository;
import com.team1.portal.domain.course.repository.CourseHistoryRepository.Row;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CourseHistoryServiceTest {
    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseHistoryRepository history = mock(CourseHistoryRepository.class);
    private final CourseHistoryService service = new CourseHistoryService(
            courses, history, JsonMapper.builder().build()
    );
    private final Instant now = Instant.parse("2026-11-12T03:00:00Z");

    // 종류별 감사 구조를 공개 필드로 변환하고 정원 null·비활성 배정·사유를 보존한다.
    @ParameterizedTest
    @ValueSource(strings = {"COURSE_UPDATE", "COURSE_ASSIGNMENTS_UPDATE", "COURSE_ENDED_ASSIGNMENTS_UPDATE",
            "SCHEDULE_UPDATE", "END_DATE_CORRECTION", "CSV_IMPORT", "COURSE_IMPORT_APPLY", "COURSE_ARCHIVE", "COURSE_RESTORE"})
    void mapsSupportedChangesWithoutExposingAuditInternals(String source) {
        String before = "{\"startDate\":\"2027-01-01\",\"endDate\":\"2027-02-01\"}";
        String after = """
                {"dates":{"startDate":"2027-01-02","endDate":"2027-02-01"},
                 "actorRole":"ADMIN","reason":null,"private":"비공개"}
                """;
        String field = "startDate";
        switch (source) {
            case "COURSE_RESTORE" -> {
                before = "{\"archivedAt\":\"2026-11-01T00:00:00Z\"}";
                after = "{\"result\":{\"course\":{\"archivedAt\":null}},\"actorRole\":\"ADMIN\"}";
                field = "archivedAt";
            }
            case "COURSE_ARCHIVE" -> {
                before = "{\"archivedAt\":null}";
                after = "{\"result\":{\"disposition\":\"ARCHIVED\"},\"actorRole\":\"ADMIN\"}";
                field = "archivedAt";
            }
            case "COURSE_UPDATE" -> {
                before = "{\"name\":\"이름\",\"capacity\":20}";
                after = "{\"details\":{\"name\":\"이름\",\"capacity\":null},\"actorRole\":\"ADMIN\"}";
                field = "capacity";
            }
            case "COURSE_ASSIGNMENTS_UPDATE", "COURSE_ENDED_ASSIGNMENTS_UPDATE" -> {
                before = "[]";
                after = """
                        {"assignees":[{"areaId":"1","userIds":["7"],"users":[
                            {"id":"7","name":"기존 이름","status":"INACTIVE","private":"비공개"}]}],
                         "actorRole":"LEADER","reason":%s}
                        """.formatted(source.equals("COURSE_ENDED_ASSIGNMENTS_UPDATE") ? "\"교체 사유\"" : "null");
                field = "assignees";
            }
            case "COURSE_IMPORT_APPLY" -> {
                before = "{\"name\":\"이전\",\"capacity\":20,\"orgUnitId\":\"1\"}";
                after = "{\"course\":{\"name\":\"이후\",\"capacity\":20,\"orgUnitId\":\"1\"},\"actorRole\":\"ADMIN\"}";
                field = "name";
            }
            case "END_DATE_CORRECTION" -> after = after.replace("\"reason\":null", "\"reason\":\"정정 사유\"");
        }
        var row = new Row("12", source, "3", "현재 이름", before, after,
                source.startsWith("CSV") || source.equals("COURSE_IMPORT_APPLY") ? "9" : null, now);
        when(courses.findById(21L)).thenReturn(Optional.of(mock(Course.class)));
        when(history.count(21L)).thenReturn(1L);
        when(history.latest(21L)).thenReturn(Optional.of(row));
        when(history.find(21L, 0, 20)).thenReturn(List.of(row));

        var result = service.changes(user(UserRoleType.ADMIN, UserStatus.ACTIVE), "21", 0, 20);

        assertEquals(now, result.lastModifiedAt());
        assertEquals("현재 이름", result.lastModifiedBy().name());
        assertEquals(1, result.totalElements());
        var change = result.items().getFirst();
        assertEquals(1, change.changes().size());
        assertEquals(field, change.changes().getFirst().field());
        assertEquals(row.importJobId(), change.importJobId());
        assertEquals(source.equals("COURSE_IMPORT_APPLY") ? "CSV_IMPORT" : source, change.source().name());
        String expectedReason = switch (source) {
            case "END_DATE_CORRECTION" -> "정정 사유";
            case "COURSE_ENDED_ASSIGNMENTS_UPDATE" -> "교체 사유";
            default -> null;
        };
        assertEquals(expectedReason, change.reason());
        if (field.equals("archivedAt")) {
            if (source.equals("COURSE_RESTORE")) {
                assertEquals("2026-11-01T00:00:00Z", change.changes().getFirst().before());
                assertNull(change.changes().getFirst().after());
            } else {
                assertNull(change.changes().getFirst().before());
                assertEquals(now, change.changes().getFirst().after());
            }
        }
        if (field.equals("capacity")) {
            assertEquals(20, change.changes().getFirst().before());
            assertNull(change.changes().getFirst().after());
        }
        if (field.equals("assignees")) {
            var assignment = (CourseResponse.AreaAssignees) ((List<?>) change.changes().getFirst().after()).getFirst();
            assertEquals("기존 이름", assignment.users().getFirst().name());
            assertEquals(UserStatus.INACTIVE, assignment.users().getFirst().status());
            assertNull(assignment.areaName());
            assertNull(assignment.users().getFirst().email());
            assertEquals(UserRoleType.LEADER, change.actor().role());
        }
        assertFalse(JsonMapper.builder().build().writeValueAsString(result).contains("private"));
    }

    // 이력이 없으면 최신 수정 정보도 비우고 범위 밖 페이지에도 실제 최신 수정자를 제공한다.
    @Test
    void keepsLatestMetadataIndependentOfRequestedPage() {
        when(courses.findById(21L)).thenReturn(Optional.of(mock(Course.class)));
        var empty = service.changes(user(UserRoleType.ADMIN, UserStatus.ACTIVE), "21", 0, 20);
        assertTrue(empty.items().isEmpty());
        assertNull(empty.lastModifiedBy());
        assertNull(empty.lastModifiedAt());
        var latest = new Row("12", "COURSE_UPDATE", null, null, "{}", "{}", null, now);
        when(history.count(21L)).thenReturn(1L);
        when(history.latest(21L)).thenReturn(Optional.of(latest));
        var outside = service.changes(user(UserRoleType.ADMIN, UserStatus.ACTIVE), "21", 3, 20);
        assertTrue(outside.items().isEmpty());
        assertNull(outside.lastModifiedBy());
        assertEquals(now, outside.lastModifiedAt());
        assertEquals(1, outside.totalElements());
    }

    // 비관리자·승인 대기·비활성·미인증 사용자는 과정과 감사 조회 전에 거부한다.
    @ParameterizedTest
    @CsvSource({"LEADER,ACTIVE,ACCESS_DENIED", "ASSIGNEE,ACTIVE,ACCESS_DENIED", "VIEWER,ACTIVE,ACCESS_DENIED",
            "ADMIN,PENDING,APPROVAL_REQUIRED", "ADMIN,INACTIVE,ACCOUNT_INACTIVE", ",,UNAUTHENTICATED"})
    void deniesUnauthorizedReads(UserRoleType role, UserStatus status, ErrorCode code) {
        var error = assertThrows(BusinessException.class, () -> service.changes(
                role == null ? null : user(role, status), "21", 0, 20));
        assertEquals(code, error.getErrorCode());
        verifyNoInteractions(courses, history);
    }

    // ID·페이지 범위 오류와 없는 과정은 기존 오류 코드로 구분한다.
    @ParameterizedTest
    @CsvSource({"01,0,20,VALIDATION_ERROR", "9223372036854775808,0,20,VALIDATION_ERROR",
            "21,-1,20,VALIDATION_ERROR", "21,0,0,VALIDATION_ERROR", "21,0,101,VALIDATION_ERROR",
            "21,2147483647,100,VALIDATION_ERROR", "21,0,20,NOT_FOUND"})
    void rejectsInvalidQueries(String id, int page, int size, ErrorCode code) {
        var error = assertThrows(BusinessException.class,
                () -> service.changes(user(UserRoleType.ADMIN, UserStatus.ACTIVE), id, page, size));
        assertEquals(code, error.getErrorCode());
        verifyNoInteractions(history);
    }

    // 관리 조회의 역할·계정 상태를 독립적으로 구성한다.
    private AuthResponse.UserInfo user(UserRoleType role, UserStatus status) {
        return new AuthResponse.UserInfo("1", "admin@example.com", "관리자", status, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null)));
    }
}
