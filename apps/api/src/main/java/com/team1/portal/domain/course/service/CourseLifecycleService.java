package com.team1.portal.domain.course.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.dto.CourseDeletionResponse;
import com.team1.portal.domain.course.dto.CourseDeletionResponse.Disposition;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseLifecycleRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class CourseLifecycleService {
    private final CourseRepository courses;
    private final CourseLifecycleRepository lifecycle;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 완료·메모와 같은 과정 잠금 안에서 이력에 따라 삭제·보관하고 감사를 함께 저장한다.
    @Transactional
    public CourseDeletionResponse delete(
            AuthResponse.UserInfo user, // 현재 인증 관리자
            String courseId, // 삭제를 요청한 과정 ID
            Long version // 마지막으로 조회한 과정 버전
    ) {
        CourseService.requireAdmin(user);
        long id = CourseService.id(courseId, "courseId");
        if (version == null || version < 0) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new ErrorResponse.FieldError("version", "조회한 0 이상의 버전을 입력해 주세요.")));
        }
        var course = courses.findLockedById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (course.getDeletedAt() != null || course.getVersion() != version) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var before = snapshot(course);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        Disposition disposition;
        if (lifecycle.hasProcessingHistory(id)) {
            course.archive(now);
            disposition = Disposition.ARCHIVED;
        } else {
            lifecycle.deleteUnprocessedChildren(id);
            courses.delete(course);
            disposition = Disposition.DELETED;
        }
        courses.flush();
        var result = new CourseDeletionResponse(course.getId().toString(), disposition);
        audits.saveAndFlush(new AuditLog(
                users.getReferenceById(Long.valueOf(user.id())),
                disposition == Disposition.ARCHIVED ? "COURSE_ARCHIVE" : "COURSE_DELETE",
                "COURSE", id,
                mapper.writeValueAsString(before),
                mapper.writeValueAsString(Map.of("result", result, "actorRole", UserRoleType.ADMIN)),
                now
        ));
        return result;
    }

    // 실제 삭제 뒤에도 대상의 식별·소속·변경 전 상태를 감사에 남긴다.
    private Snapshot snapshot(Course course) {
        return new Snapshot(
                course.getId(),
                course.getExternalKey(),
                course.getName(),
                course.getBusiness().getId(),
                course.getOrgUnit().getId(),
                course.getVersion(),
                course.getDeletedAt()
        );
    }

    private record Snapshot(
            long id, // 처리 대상 과정 ID

            String externalKey, // 삭제 전 외부 식별 키

            String name, // 삭제 전 과정명

            long businessId, // 삭제 전 사업

            long orgUnitId, // 삭제 전 담당 조직

            long version, // 요청 시점의 과정 버전

            Instant archivedAt // 처리 전 보관 시각, 최초 삭제 요청은 null
    ) {
    }
}
