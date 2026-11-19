package com.team1.portal.domain.course.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.dto.CourseRestorationResponse;
import com.team1.portal.domain.course.dto.RestoreCourseRequest;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
@RequiredArgsConstructor
public class CourseRestoreService {
    private final TemplateManagementLock templateChanges;
    private final CourseRepository courses;
    private final TaskRecalculationService recalculation;
    private final CourseService reads;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 규칙 공유 잠금→과정 잠금 순서로 복원·최신 재계산·감사를 함께 저장한다.
    @Transactional
    public CourseRestorationResponse restore(
            AuthResponse.UserInfo user, // 현재 인증 관리자
            String courseId, // 보관 과정 ID
            RestoreCourseRequest request // 조회한 과정 버전
    ) {
        CourseService.requireAdmin(user);
        long id = CourseService.id(courseId, "courseId");
        templateChanges.forGeneration();
        var course = courses.findLockedById(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (course.getDeletedAt() == null || course.getVersion() != request.version()
                || !course.getBusiness().isActive() || !course.getOrgUnit().isActive()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var before = new Before(course.getDeletedAt(), course.getVersion());
        course.restore();
        var result = recalculation.recalculateRestoredCourse(id);
        courses.flush();
        var response = new CourseRestorationResponse(reads.detail(user, courseId).course(), result);
        audits.saveAndFlush(new AuditLog(
                users.getReferenceById(Long.valueOf(user.id())), "COURSE_RESTORE", "COURSE", id,
                mapper.writeValueAsString(before),
                mapper.writeValueAsString(new After(response, UserRoleType.ADMIN)),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
        return response;
    }

    private record Before(
            Instant archivedAt, // 해제 전 보관 시각

            long version // 복원 요청 전 버전
    ) {
    }

    private record After(
            CourseRestorationResponse result, // 복원 후 과정과 실제 재계산 결과

            UserRoleType actorRole // 복원 당시 관리자 역할
    ) {
    }
}
