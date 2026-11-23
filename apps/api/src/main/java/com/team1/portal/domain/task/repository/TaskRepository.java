package com.team1.portal.domain.task.repository;

import com.team1.portal.domain.task.entity.Task;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;
import java.util.Optional;
import java.time.LocalDate;

public interface TaskRepository extends JpaRepository<Task, Long>, JpaSpecificationExecutor<Task> {
    // 엔티티를 먼저 로딩하지 않고 잠금 순서에 필요한 과정 ID만 조회
    @Query("select t.course.id from Task t where t.id = :id")
    Optional<Long> findCourseId(@Param("id") Long id);

    // 같은 업무의 상태 전이를 직렬화하며 불필요한 외부 조인 잠금은 사용하지 않음
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Task t where t.id = :id")
    Optional<Task> findLockedById(@Param("id") Long id);

    // 과정 잠금 뒤 현재 업무 전체를 ID 순서로 잠가 재계산과 완료 처리를 직렬화
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Task t where t.course.id = :courseId and t.superseded = false order by t.id")
    java.util.List<Task> findAllLockedByCourseId(@Param("courseId") Long courseId);

    // 변경된 휴일 범위와 현재 보정 구간이 겹치는 미보관 과정의 ID를 선택한다.
    @Query("""
            select distinct t.course.id from Task t
            where t.course.deletedAt is null and t.superseded = false and t.status = 'TODO'
              and t.dueDate <= :last and t.rawDueDate >= :first
            order by t.course.id
            """)
    List<Long> findHolidayAffectedCourseIds(@Param("first") LocalDate first, @Param("last") LocalDate last);

    // 과정 잠금 이후에도 마감 보정 대상인 미완료 업무만 ID순으로 잠근다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select t from Task t where t.course.id = :courseId and t.superseded = false and t.status = 'TODO'
              and t.dueDate <= :last and t.rawDueDate >= :first order by t.id
            """)
    List<Task> findHolidayTargetsLocked(
            @Param("courseId") Long courseId, @Param("first") LocalDate first, @Param("last") LocalDate last
    );

    // 배정만 바꾸면 변경 영역의 현재 TODO만 잠가 실제 영향 건수를 계산
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select t from Task t where t.course.id = :courseId and t.superseded = false
              and t.status = 'TODO' and t.area.id in :areaIds order by t.id
            """)
    java.util.List<Task> findAssignmentTargetsLocked(
            @Param("courseId") Long courseId, // 먼저 잠근 변경 과정
            @Param("areaIds") java.util.Collection<Long> areaIds // 실제 배정이 바뀌는 영역
    );

    // CSV 미리보기 대상 과정의 현재 업무와 참조 템플릿을 잠금 없이 일괄 조회
    @EntityGraph(attributePaths = {"template"})
    @Query("select t from Task t where t.course.id in :courseIds and t.superseded = false order by t.course.id, t.id")
    java.util.List<Task> findCurrentByCourseIds(
            @Param("courseIds") java.util.Collection<Long> courseIds // 같은 사업의 기존 대상만 조회
    );

    // 같은 기간의 현재 업무를 잠가 완료 취소가 중복 발생분을 만들지 않게 함
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select t from Task t where t.course.id = :courseId and t.template.id = :templateId
              and t.id <> :excludedId and t.superseded = false
              and t.referenceTypeSnapshot = com.team1.portal.domain.template.entity.ReferenceType.MONTH_END
              and t.periodStart = :start and t.periodEnd = :end
            """)
    Optional<Task> findLiveMonthlySibling(
            @Param("courseId") Long courseId, // 이미 잠근 과정
            @Param("templateId") Long templateId, // 적용 템플릿
            @Param("excludedId") Long excludedId, // 취소 중인 원본 업무
            @Param("start") LocalDate start, // 대응한 현재 주기 시작
            @Param("end") LocalDate end // 대응한 현재 주기 종료
    );

    // 이전 기준 완료 기록을 제외하고 현재 템플릿의 단일 기준과 같은 업무만 선택
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select t from Task t where t.course.id = :courseId and t.template.id = :templateId
              and t.id <> :excludedId and t.superseded = false
              and t.referenceTypeSnapshot <> com.team1.portal.domain.template.entity.ReferenceType.MONTH_END
              and t.referenceTypeSnapshot = t.template.referenceType
            """)
    Optional<Task> findLiveSingleSibling(
            @Param("courseId") Long courseId, // 이미 잠근 과정
            @Param("templateId") Long templateId, // 적용 템플릿
            @Param("excludedId") Long excludedId // 취소 중인 원본 업무
    );

    // 권한·필터를 먼저 적용하고 응답에 필요한 단일 관계를 함께 조회
    @Override
    @EntityGraph(attributePaths = {"course", "course.orgUnit", "area", "business"})
    Page<Task> findAll(Specification<Task> spec, Pageable pageable);

    // 현재 템플릿을 읽지 않고 저장된 업무 스냅샷과 과정·영역만 조회
    @Override
    @EntityGraph(attributePaths = {"course", "course.orgUnit", "area", "business"})
    Optional<Task> findById(Long id);
}
