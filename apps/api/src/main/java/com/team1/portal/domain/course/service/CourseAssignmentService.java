package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.dto.CourseAssignmentResponse;
import com.team1.portal.domain.course.dto.CourseResponse;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CourseAssignmentService {
    private final CourseRepository courses;
    private final CourseAssigneeRepository assignments;
    private final AreaRepository areas;
    private final CourseAssignmentPolicy policy;
    private final Clock clock;

    // 전체 조회 권한을 확인한 뒤 현재 배정과 과정 version만 반환하며 아무 배정도 변경하지 않음
    public CourseAssignmentResponse context(AuthResponse.UserInfo user, String courseId) {
        policy.requireActive(user);
        long id = id(courseId);
        var course = courses.findById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var current = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(id));
        var access = policy.access(user, course, current, areas.findAll());
        boolean ended = course.getEndDate().isBefore(LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul"))));
        boolean replaceable = access.admin() || current.stream().anyMatch(value -> value.getArea().isActive()
                && value.getUser().getStatus() == UserStatus.INACTIVE
                && access.processingAreaIds().contains(value.getArea().getId()));
        return new CourseAssignmentResponse(new CourseAssignmentResponse.CourseInfo(course.getId().toString(),
                course.getBusiness().getId().toString(), course.getOrgUnit().getId().toString(), course.getVersion(),
                ended, CourseResponse.groupedAssignments(current)),
                new CourseAssignmentResponse.Permissions(!ended && replaceable, ended && access.admin()));
    }

    // 양의 정수 과정 ID만 조회하고 범위 초과도 공통 입력 오류로 안내
    private static long id(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new ErrorResponse.FieldError("courseId", "양의 정수 ID를 입력해 주세요.")));
        }
    }
}
