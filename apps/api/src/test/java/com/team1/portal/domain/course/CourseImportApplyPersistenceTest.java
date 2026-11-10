package com.team1.portal.domain.course;

import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.template.entity.ReferenceType;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CourseImportApplyPersistenceTest extends CourseImportApplyPersistenceSupport {

    // 실제 신규 생성·버전·업무·감사를 확인하고 재전송해도 다시 생성하지 않음
    @Test
    void createsAndReplaysWithoutDuplicating() throws Exception {
        String external = "CSV-" + UUID.randomUUID();
        var preview = upload(line(external, "신규", org, start, first.getEmail()));
        var result = apply(preview);
        em.clear();
        assertEquals(CourseImportJob.Status.APPLIED, result.job().status());
        assertEquals(1, result.job().version());
        assertEquals(1, result.job().result().get("addedCount").asInt());
        assertEquals(2, result.job().result().get("recalculation").get("createdTaskCount").asInt());
        long id = em.createQuery("select c.id from Course c where c.externalKey = :key", Long.class)
                .setParameter("key", external).getSingleResult();
        assertEquals(2, tasks.findAllLockedByCourseId(id).size());
        assertEquals(1, assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(id)).size());
        assertEquals(result, apply(preview));
        assertEquals(1, auditCount(Long.parseLong(preview.job().id()), "COURSE_IMPORT"));
    }

    // 일정 변경 대상의 업무가 미리보기 후 완료되면 과거 재계산 계획 적용을 거부
    @Test
    void rejectsStaleScheduleTaskStateAfterPreview() throws Exception {
        var course = existing("유지 원본");
        String line = line(course.getExternalKey(), course.getName(), org, start.plusDays(1), first.getEmail());
        var stale = upload(line);
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        assertApplyConflict(stale);
        assertEquals(CourseImportJob.Status.PREVIEW, jobs.findById(Long.parseLong(stale.job().id())).orElseThrow().getStatus());
    }

    // 무변경 과정에서 업무가 완료돼도 적용을 허용하고 완료·과정 버전을 보존
    @Test
    void appliesUnchangedRowAfterTaskCompletion() throws Exception {
        var course = existing("무변경 과정");
        var preview = upload(line(course.getExternalKey(), course.getName(), org, start, first.getEmail()));
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        var result = apply(preview).job().result();
        em.refresh(course);
        em.refresh(task);
        assertEquals(1, result.get("unchangedCount").asInt());
        assertEquals(0, result.get("recalculation").get("updatedTaskCount").asInt());
        assertEquals(0, course.getVersion());
        assertEquals("DONE", task.getStatus());
    }

    // 같은 파일의 일정 변경은 반영하면서 무변경 과정의 업무 완료는 보존
    @Test
    void appliesMixedRowsAfterUnchangedCourseTaskCompletion() throws Exception {
        var unchanged = existing("무변경 혼합 과정");
        var scheduled = existing("일정 변경 혼합 과정");
        var preview = upload(
                line(unchanged.getExternalKey(), unchanged.getName(), org, start, first.getEmail()) + "\n"
                        + line(scheduled.getExternalKey(), scheduled.getName(), org, start.plusDays(1), first.getEmail())
        );
        var task = tasks.findAllLockedByCourseId(unchanged.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        var result = apply(preview).job().result();
        em.refresh(unchanged);
        em.refresh(scheduled);
        em.refresh(task);
        assertEquals(1, result.get("unchangedCount").asInt());
        assertEquals(1, result.get("changedCount").asInt());
        assertEquals(0, unchanged.getVersion());
        assertEquals(start.plusDays(1), scheduled.getStartDate());
        assertEquals("DONE", task.getStatus());
    }

    // 이름만 바뀌는 과정의 업무 완료는 적용을 막지 않으며 완료 원형을 유지
    @Test
    void appliesDetailsAfterTaskCompletion() throws Exception {
        var course = existing("정보 변경 원본");
        var preview = upload(line(course.getExternalKey(), "변경한 이름", org, start, first.getEmail()));
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        assertEquals(1, apply(preview).job().result().get("changedCount").asInt());
        em.refresh(course);
        em.refresh(task);
        assertEquals("변경한 이름", course.getName());
        assertEquals(1, course.getVersion());
        assertEquals("DONE", task.getStatus());
    }

    // 배정만 바꾸면 완료 상태 변경을 허용하고 실제 적용 시점의 남은 TODO만 영향 건수로 계산
    @Test
    void appliesAssignmentsAfterTaskCompletionUsingCurrentTodoCount() throws Exception {
        var course = existing("배정 변경 원본");
        var preview = upload(line(course.getExternalKey(), course.getName(), org, start, second.getEmail()));
        var task = tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(value -> value.getReferenceTypeSnapshot() == ReferenceType.COURSE_START).findFirst().orElseThrow();
        task.complete();
        em.flush();
        var result = apply(preview).job().result();
        assertEquals(1, result.get("changedCount").asInt());
        assertEquals(1, result.get("assignmentChangedTaskCount").asInt());
        em.refresh(task);
        assertEquals("DONE", task.getStatus());
        assertEquals(List.of(second.getId()), assignments
                .findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId())).stream()
                .map(value -> value.getUser().getId()).toList());
    }

    // 비활성 사업·폐쇄 조직의 기존 과정 수정은 실제 CSV HTTP 적용까지 허용
    @Test
    void updatesExistingCourseInInactiveBusinessAndClosedOrganization() throws Exception {
        var course = existing("기존 과정");
        ReflectionTestUtils.setField(org, "active", false);
        ReflectionTestUtils.setField(org, "closed", true);
        ReflectionTestUtils.setField(business, "active", false);
        em.flush();
        var preview = upload(line(course.getExternalKey(), "비활성 참조 수정", org, start, first.getEmail()));
        assertEquals(1, preview.job().summary().changedCount());
        assertEquals(0, preview.job().summary().errorRowCount());
        assertEquals(1, apply(preview).job().result().get("changedCount").asInt());
        em.refresh(course);
        assertEquals("비활성 참조 수정", course.getName());
        assertEquals(1, course.getVersion());
    }
}
