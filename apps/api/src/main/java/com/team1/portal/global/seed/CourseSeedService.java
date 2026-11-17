package com.team1.portal.global.seed;

import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@Profile("development-seed")
@RequiredArgsConstructor
public class CourseSeedService {
    private final BusinessRepository businesses;
    private final OrgUnitRepository orgUnits;
    private final AreaRepository areas;
    private final UserRepository users;
    private final CourseRepository courses;
    private final CourseAssigneeRepository assignments;
    private final TaskGenerationService generation;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    // 목록·계정·휴일 입력 뒤 원본 템플릿 → 과정·배정·업무 → 과거 이력 순서로 반영
    @Transactional(propagation = Propagation.MANDATORY)
    public Result apply(
            List<CourseSeedCsv.TemplateRow> templates, // 원본 템플릿 전체
            List<CourseSeedCsv.CourseRow> courseRows, // 원본 정상 과정 전체
            List<CourseSeedCsv.LogRow> logs // 원본 처리 기록 전체
    ) {
        for (int i = 0; i < templates.size(); i++) {
            applyTemplate(templates.get(i), i);
        }
        int createdCourses = 0;
        int createdTasks = 0;
        List<String> warnings = new ArrayList<>();
        for (var row : courseRows) {
            if (courses.existsByExternalKey(row.externalKey())) {
                continue;
            }
            var business = businesses.findByName(row.business()).orElseThrow();
            var org = orgUnits.findByName(row.org()).orElseThrow();
            var input = new CreateCourseRequest(
                    business.getId().toString(), row.externalKey(), org.getId().toString(), row.name(),
                    row.start(), row.end(), row.capacity(), List.of()
            );
            var course = new Course(business, org, input);
            courses.saveAndFlush(course);
            for (var assignment : row.assignments().entrySet()) {
                var area = areas.findByCode(assignment.getKey()).orElseThrow();
                for (String email : assignment.getValue()) {
                    var user = users.findByEmail(email);
                    if (user.isEmpty()) {
                        warnings.add(row.externalKey() + ": 미등록 이메일 " + email + " 미배정");
                        continue;
                    }
                    // 과거 배정은 원본대로 보존. 신규 API의 활성·동일 조직 후보 검증과 구분
                    assignments.save(new CourseAssignee(course, area, user.get()));
                }
            }
            assignments.flush();
            createdTasks += generation.generate(course);
            createdCourses++;
        }
        int importedLogs = 0;
        for (var row : logs) {
            if (applyLog(row, warnings)) {
                importedLogs++;
            }
        }
        if (templates.stream().anyMatch(row -> !row.tags().isEmpty() || !row.linkedDoc().isEmpty())) {
            warnings.add("원본 CSV의 태그·연결 문서는 시드에서 자동 연결하지 않습니다. 필요한 연결은 템플릿 API에서 지정해 주세요.");
        }
        return new Result(templates.size(), createdCourses, createdTasks, importedLogs, List.copyOf(warnings));
    }

    // 원본 템플릿 키를 기준으로 같은 ID를 유지하고 저장 가능한 필드를 그대로 반영
    private void applyTemplate(CourseSeedCsv.TemplateRow row, int order) {
        long businessId = businesses.findByName(row.business()).orElseThrow().getId();
        long areaId = areas.findByName(row.area()).orElseThrow().getId();
        jdbc.update("""
                INSERT INTO task_templates(business_id, area_id, template_key, title, phase, reference_type,
                    default_offset_days, long_offset_days, short_offset_days, performer, system_name,
                    requires_review, sort_order, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())
                ON CONFLICT (business_id, template_key) DO UPDATE SET
                    area_id = EXCLUDED.area_id, title = EXCLUDED.title, phase = EXCLUDED.phase,
                    reference_type = EXCLUDED.reference_type, default_offset_days = EXCLUDED.default_offset_days,
                    long_offset_days = EXCLUDED.long_offset_days, short_offset_days = EXCLUDED.short_offset_days,
                    performer = EXCLUDED.performer, system_name = EXCLUDED.system_name,
                    requires_review = EXCLUDED.requires_review, sort_order = EXCLUDED.sort_order,
                    updated_at = now()
                """, businessId, areaId, row.key(), row.name(), nullable(row.stage()), row.base().name(),
                row.offset(), row.longOffset(), row.shortOffset(), nullable(row.performer()), nullable(row.system()),
                row.review(), order);
    }

    // 원본 행의 고정 요청 ID로 중복 입력을 막고 실제 처리자·시각을 보존
    private boolean applyLog(CourseSeedCsv.LogRow row, List<String> warnings) {
        UUID requestId = UUID.nameUUIDFromBytes(
                ("original-seed:" + json.writeValueAsString(row.original())).getBytes(StandardCharsets.UTF_8)
        );
        if (Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM task_action_logs WHERE request_id = ?)", Boolean.class, requestId
        ))) {
            return false;
        }
        Long taskId = jdbc.queryForObject("""
                SELECT t.id FROM tasks t
                JOIN courses c ON c.id = t.course_id
                JOIN task_templates template ON template.id = t.template_id
                WHERE c.external_key = ? AND template.template_key = ? AND t.occurrence_no = ?
                  AND NOT t.is_superseded
                """, Long.class, row.courseKey(), row.templateKey(), row.cycle());
        String actorEmail = actorEmail(row);
        if (!actorEmail.equals(row.actor())) {
            warnings.add(row.courseKey() + "/" + row.templateKey()
                    + ": 원본 취소자 " + row.actor() + " → " + actorEmail
                    + " 매핑 (해당 종료 조직에 리더가 없어 FAQ에 따라 관리자 취소로 입력)");
        }
        var actor = users.findByEmail(actorEmail).orElseThrow();
        String role = jdbc.queryForObject("""
                SELECT role FROM user_roles WHERE user_id = ?
                ORDER BY CASE role WHEN 'ADMIN' THEN 0 WHEN 'LEADER' THEN 1 ELSE 2 END LIMIT 1
                """, String.class, actor.getId());
        if (row.action().equals("CANCEL_COMPLETION") && !role.equals("LEADER") && !role.equals("ADMIN")) {
            throw new IllegalArgumentException("원본 취소 기록의 상위 역할을 확인해 주세요.");
        }
        Long targetId = null;
        if (row.action().equals("CANCEL_COMPLETION")) {
            targetId = jdbc.queryForObject("""
                    SELECT a.id FROM task_action_logs a
                    WHERE a.task_id = ? AND a.action = 'COMPLETE'
                      AND NOT EXISTS(SELECT 1 FROM task_action_logs x WHERE x.target_action_log_id = a.id)
                    ORDER BY a.created_at DESC, a.id DESC LIMIT 1
                    """, Long.class, taskId);
        }
        jdbc.update("""
                INSERT INTO task_action_logs(task_id, actor_id, actor_role, target_action_log_id,
                    action, memo, task_snapshot, request_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?,
                    (SELECT to_jsonb(t) FROM tasks t WHERE t.id = ?), ?, ?)
                """, taskId, actor.getId(), role, targetId, row.action(), nullable(row.memo()), taskId,
                requestId, java.sql.Timestamp.from(row.at().toInstant()));
        String status = switch (row.action()) {
            case "COMPLETE" -> "DONE";
            case "REVIEW" -> "REVIEWED";
            case "CANCEL_COMPLETION" -> "TODO";
            default -> throw new IllegalArgumentException("원본 처리 동작을 확인해 주세요.");
        };
        jdbc.update("UPDATE tasks SET status = ?, updated_at = ?, version = version + 1 WHERE id = ?",
                status, java.sql.Timestamp.from(row.at().toInstant()), taskId);
        return true;
    }

    // 초기 레퍼런스의 본인 취소 1건만 FAQ 22번에 맞게 관리자 취소로 입력
    // C-0017~1의 종료 조직에는 원본 리더가 없으므로 admin01을 사용. CSV·시각·메모는 유지
    static String actorEmail(CourseSeedCsv.LogRow row) {
        if (row.courseKey().equals("C-0017~1")
                && row.templateKey().equals("T1-15")
                && row.cycle() == 0
                && row.action().equals("CANCEL_COMPLETION")
                && row.actor().equals("user09@example.com")
                && row.at().equals(java.time.OffsetDateTime.parse("2026-09-22T12:04:00+09:00"))) {
            return "admin01@example.com";
        }
        return row.actor();
    }

    // 빈 선택 문자열을 DB null로 변환
    private static String nullable(String value) {
        return value.isEmpty() ? null : value;
    }

    public record Result(
            int templateCount, // 반영한 원본 템플릿 수
            int createdCourses, // 신규 원본 과정 수
            int createdTasks, // 신규 생성 업무 수
            int importedLogs, // 신규 입력한 원본 처리 이력 수
            List<String> warnings // 미등록 이메일·미지원 연결 안내
    ) {
    }
}
