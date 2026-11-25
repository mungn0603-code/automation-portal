package com.team1.portal.domain.course.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class CourseAssignmentPolicy {
    private final TaskReadPolicy reads;

    // 다른 업무와 같은 현재 계정 상태 검사를 DB 조회 전에 적용
    public void requireActive(AuthResponse.UserInfo user) {
        reads.requireActive(user);
    }

    // 전체 배정의 공개 범위와 리더의 실제 처리 영역을 분리해 판정
    public Access access(
            AuthResponse.UserInfo user, // 현재 계정·복수 역할·소속 영역
            Course course, // 대상 과정과 조직
            List<CourseAssignee> assignments, // 비활성 담당자도 포함한 현재 배정
            List<Area> areas // 등록된 전체 영역, 비활성 영역 포함
    ) {
        return access(user, course, assignments, areas, false);
    }

    // 관리자 읽기 전용 상세 조회에서만 보관 과정의 전체 배정을 허용한다.
    Access access(
            AuthResponse.UserInfo user, // 현재 계정과 역할
            Course course, // 배정을 조회하거나 변경할 과정
            List<CourseAssignee> assignments, // 현재 전체 배정
            List<Area> areas, // 등록된 영역
            boolean allowArchivedRead // 관리자 읽기 전용 조회 여부
    ) {
        requireActive(user);
        boolean admin = user.roles().stream().anyMatch(role -> role.role() == UserRoleType.ADMIN);
        boolean leader = user.roles().stream().anyMatch(role -> role.role() == UserRoleType.LEADER);
        if (!admin && !leader) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        if (course.getDeletedAt() != null && !(allowArchivedRead && admin)) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        if (admin) {
            return new Access(true, areas.stream().map(Area::getId).collect(Collectors.toSet()));
        }
        var assignedAreas = assignments.stream().map(value -> value.getArea().getId()).collect(Collectors.toSet());
        var ownAreas = assignments.stream().filter(value -> value.getUser().getId().toString().equals(user.id()))
                .map(value -> value.getArea().getId()).collect(Collectors.toSet());
        boolean fullRead = areas.stream().filter(area -> area.isActive() || assignedAreas.contains(area.getId()))
                .allMatch(area -> reads.canRead(user, course, area, !ownAreas.isEmpty(), ownAreas.contains(area.getId())));
        var processing = areas.stream().filter(area -> reads.canProcessAsLeader(user, course, area))
                .map(Area::getId).collect(Collectors.toSet());
        // 영역이 없는 초기 설정에서도 지정 조직 리더·폐쇄 조직 리더만 빈 전체 배정을 조회
        boolean emptyScope = course.getOrgUnit().isClosed() || user.roles().stream().anyMatch(role ->
                role.role() == UserRoleType.LEADER && role.leaderType() == LeaderType.ORG_UNIT
                        && role.orgUnit() != null && role.orgUnit().id().equals(course.getOrgUnit().getId().toString()));
        if (!fullRead || (processing.isEmpty() && !(areas.isEmpty() && emptyScope))) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return new Access(false, processing);
    }

    public record Access(
            boolean admin, // 관리자 전체 변경 범위
            Set<Long> processingAreaIds // 전체 조회가 허용된 리더의 실제 처리 영역
    ) {
        // 호출자가 처리 범위를 임의로 넓히지 못하도록 불변 복사
        public Access {
            processingAreaIds = Set.copyOf(processingAreaIds);
        }
    }
}
