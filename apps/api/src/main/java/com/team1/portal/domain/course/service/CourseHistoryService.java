package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.dto.CourseHistoryResponse;
import com.team1.portal.domain.course.dto.CourseHistoryResponse.*;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.repository.CourseHistoryRepository;
import com.team1.portal.domain.course.repository.CourseHistoryRepository.Row;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class CourseHistoryService {
    private final CourseRepository courses;
    private final CourseHistoryRepository history;
    private final ObjectMapper mapper;

    // 관리자에게 같은 스냅샷의 통합 이력·전체 건수·최신 수정 정보를 제공한다.
    public CourseHistoryResponse changes(AuthResponse.UserInfo user, String courseId, int page, int size) {
        CourseService.requireAdmin(user);
        if (page < 0 || (long) page * size > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 확인해 주세요.");
        }
        if (size < 1 || size > 100) {
            throw invalid("size", "size는 1~100이어야 합니다.");
        }
        long id = CourseService.id(courseId, "courseId");
        courses.findById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        long total = history.count(id);
        var latest = history.latest(id).orElse(null);
        return new CourseHistoryResponse(
                latest == null ? null : actor(latest, mapper.readTree(latest.afterData())),
                latest == null ? null : latest.createdAt(),
                history.find(id, page, size).stream().map(this::change).toList(), page, size, total,
                (int) ((total + size - 1) / size)
        );
    }

    // 감사 종류별 구조를 해석하되 실제 달라진 공개 필드만 반환한다.
    private Change change(Row row) {
        var before = mapper.readTree(row.beforeData());
        var after = mapper.readTree(row.afterData());
        var changes = new ArrayList<FieldChange>();
        Source source;
        switch (row.source()) {
            case "COURSE_RESTORE" -> {
                source = Source.COURSE_RESTORE;
                add(changes, "archivedAt", before.path("archivedAt"),
                        after.path("result").path("course").path("archivedAt"));
            }
            case "COURSE_ARCHIVE" -> {
                source = Source.COURSE_ARCHIVE;
                changes.add(new FieldChange("archivedAt", value("archivedAt", before.path("archivedAt")),
                        row.createdAt()));
            }
            case "COURSE_UPDATE" -> {
                source = Source.COURSE_UPDATE;
                compare(changes, before, after.path("details"), List.of("name", "capacity"));
            }
            case "COURSE_ASSIGNMENTS_UPDATE", "COURSE_ENDED_ASSIGNMENTS_UPDATE" -> {
                source = Source.valueOf(row.source());
                add(changes, "assignees", before, after.path("assignees"));
            }
            case "COURSE_IMPORT_APPLY" -> {
                source = Source.CSV_IMPORT;
                compare(changes, before, after.path("course"),
                        List.of("name", "capacity", "orgUnitId", "startDate", "endDate", "assignees"));
            }
            default -> {
                source = Source.valueOf(row.source());
                compare(changes, before, after.path("dates"), List.of("startDate", "endDate"));
            }
        }
        return new Change(row.id(), source, row.importJobId(), changes, actor(row, after),
                after.path("reason").asString(null), row.createdAt());
    }

    // 공개 대상 필드만 변경 전후 값을 비교한다.
    private void compare(List<FieldChange> changes, JsonNode before, JsonNode after, List<String> fields) {
        for (String field : fields) {
            add(changes, field, before.path(field), after.path(field));
        }
    }

    // 같은 값은 생략하고 담당자 정보도 공개 DTO가 허용한 필드만 반환한다.
    private void add(List<FieldChange> changes, String field, JsonNode before, JsonNode after) {
        if (!before.equals(after)) {
            changes.add(new FieldChange(field, value(field, before), value(field, after)));
        }
    }

    // 배정은 저장 당시 표시 정보를 유지하고 그 외 필드는 JSON 기본 값으로 반환한다.
    private Object value(String field, JsonNode node) {
        if (node.isNull() || node.isMissingNode()) {
            return null;
        }
        if ("assignees".equals(field)) {
            return List.of(mapper.treeToValue(node, CourseResponse.AreaAssignees[].class));
        }
        return mapper.treeToValue(node, Object.class);
    }

    // 이름은 현재 값으로 표시하되 역할은 감사에 저장된 당시 값을 사용한다.
    private Actor actor(Row row, JsonNode after) {
        if (row.actorId() == null) {
            return null;
        }
        String role = after.path("actorRole").asString(null);
        return new Actor(row.actorId(), row.actorName(), role == null ? null : UserRoleType.valueOf(role));
    }

    // 잘못된 페이지 입력을 기존 공통 오류 형식으로 알린다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}
