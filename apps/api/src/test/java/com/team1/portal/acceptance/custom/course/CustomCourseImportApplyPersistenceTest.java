package com.team1.portal.acceptance.custom.course;

import com.team1.portal.domain.course.CourseImportApplyPersistenceSupport;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.task.entity.Task;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CustomCourseImportApplyPersistenceTest extends CourseImportApplyPersistenceSupport {

    // T019: 없는 이메일은 경고로 확인하고 적용하면 과정만 등록되며 담당 배정은 만들지 않음
    // 담당자 칸에 없는 이메일 - 경고 후 미배정으로 등록
    @Test
    void T019_unknownEmailRegistersUnassignedCourseAfterWarningConfirmation() throws Exception {
        String key = "CSV-" + UUID.randomUUID();
        var preview = upload(line(key, "미배정", org, start, UUID.randomUUID() + "@example.com"));
        assertEquals(1, preview.job().summary().warningRowCount());
        assertEquals("UNKNOWN_ASSIGNEE", imports.rows(user(), preview.job().id(), 0, 20)
                .items().getFirst().warnings().getFirst().code());
        apply(preview);
        long id = em.createQuery("select c.id from Course c where c.externalKey = :key", Long.class)
                .setParameter("key", key).getSingleResult();
        assertTrue(assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(id)).isEmpty());
    }

    // T020: 세미콜론 공동 배정을 실제 저장하고 기존 행·업무를 보존하며 부모 버전만 한 번 증가
    // 담당자 칸에 ';'로 여러 명 입력 - 공동 담당으로 등록
    @Test
    void T020_storesSharedAssignmentsAndKeepsExistingRows() throws Exception {
        var course = existing("배정 원본");
        var kept = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId())).getFirst();
        var before = tasks.findAllLockedByCourseId(course.getId());
        var versions = before.stream().map(Task::getVersion).toList();
        var dates = before.stream().map(Task::getDueDate).toList();
        var preview = upload(line(course.getExternalKey(), course.getName(), org, start,
                first.getEmail() + ";" + second.getEmail()));
        var result = apply(preview);
        em.clear();
        assertEquals(1, em.find(Course.class, course.getId()).getVersion());
        assertEquals(1, em.find(Course.class, course.getId()).getScheduleRevision());
        assertNotNull(em.find(CourseAssignee.class, kept.getId()));
        assertEquals(List.of(first.getId(), second.getId()), assignments
                .findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(course.getId())).stream()
                .map(value -> value.getUser().getId()).toList());
        assertEquals(2, result.job().result().get("assignmentChangedTaskCount").asInt());
        var after = tasks.findAllLockedByCourseId(course.getId());
        assertEquals(versions, after.stream().map(Task::getVersion).toList());
        assertEquals(dates, after.stream().map(Task::getDueDate).toList());
        assertEquals(0, auditCount(course.getId(), "COURSE"));
    }

    // T021: 파일 누락 안내에 기존 과정을 표시하고 다른 행을 적용해도 기존 과정·업무는 그대로 유지
    // 이전 파일에 있던 과정이 이번 파일에 없음 - 과정을 지우지 않고 미리보기에 '이번 파일에 없음' 표시 (과정별 삭제는 별도 기능)
    @Test
    void T021_missingCourseSurvivesAnotherCourseImport() throws Exception {
        var old = existing("파일 누락");
        var ids = tasks.findAllLockedByCourseId(old.getId()).stream().map(Task::getId).toList();
        var preview = upload(line("CSV-" + UUID.randomUUID(), "다른 과정", org, start, first.getEmail()));
        assertTrue(imports.missingCourses(user(), preview.job().id(), 0, 20).items().stream()
                .anyMatch(value -> value.id().equals(old.getId().toString())));
        apply(preview);
        em.clear();
        assertEquals("파일 누락", em.find(Course.class, old.getId()).getName());
        assertEquals(ids, tasks.findAllLockedByCourseId(old.getId()).stream().map(Task::getId).toList());
    }

    // T022: 조직·배정 변경 감사 한 건에 파일명·처리자·시각·건수와 과정 전후 값을 보존
    // 가져오기 적용 - AuditLog 1건(파일명, 처리자, 시각, 건수) + 바뀐 과정별 변경 내용 저장
    @Test
    void T022_auditsOrganizationAndAssignmentChangesTogether() throws Exception {
        var course = existing("이동 원본");
        var preview = upload(line(course.getExternalKey(), "이동 완료", destination, start, moved.getEmail()));
        var result = apply(preview);
        em.clear();
        var saved = em.find(Course.class, course.getId());
        assertEquals(destination.getId(), saved.getOrgUnit().getId());
        assertEquals("이동 완료", saved.getName());
        var audit = em.createQuery("select a from AuditLog a where a.targetType = 'COURSE_IMPORT' and a.targetId = :id",
                        com.team1.portal.domain.audit.entity.AuditLog.class)
                .setParameter("id", Long.parseLong(preview.job().id())).getResultList();
        assertEquals(1, audit.size());
        assertEquals(admin.getId(), audit.getFirst().getActor().getId());
        assertNotNull(audit.getFirst().getCreatedAt());
        var details = mapper.readTree(audit.getFirst().getAfterData());
        assertEquals("courses.csv", details.get("fileName").asString());
        assertEquals("ADMIN", details.get("actorRole").asString());
        assertEquals(1, details.get("result").get("changedCount").asInt());
        assertEquals(1, details.get("courses").size());
        assertEquals("이동 원본", details.get("courses").get(0).get("before").get("name").asString());
        assertEquals("이동 완료", details.get("courses").get(0).get("after").get("name").asString());
        assertEquals(1, saved.getVersion());
        assertEquals(1, saved.getScheduleRevision());
        var current = assignments.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(List.of(saved.getId()));
        assertEquals(List.of(moved.getId()), current.stream().map(value -> value.getUser().getId()).toList());
        assertEquals(2, result.job().result().get("assignmentChangedTaskCount").asInt());
    }
}
