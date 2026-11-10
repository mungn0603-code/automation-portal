package com.team1.portal.acceptance.common.course;

import com.team1.portal.domain.course.CourseImportApplyPersistenceSupport;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.course.entity.CourseImportRow;
import com.team1.portal.domain.task.entity.Task;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CommonCourseImportApplyPersistenceTest extends CourseImportApplyPersistenceSupport {

    // C03: 같은 CSV 재업로드는 전부 그대로이며 두 번째 적용도 업무·과정 버전을 늘리지 않음
    // 같은 CSV를 두 번 가져오기 - 두 번째 미리보기는 전부 '그대로', 할 일 중복 생성 0건
    @Test
    void C03_reimportDoesNotDuplicateTasks() throws Exception {
        String key = "CSV-" + UUID.randomUUID();
        String csv = line(key, "재입력", org, start, first.getEmail());
        apply(upload(csv));
        var course = em.createQuery("select c from Course c where c.externalKey = :key", Course.class)
                .setParameter("key", key).getSingleResult();
        var taskIds = tasks.findAllLockedByCourseId(course.getId()).stream().map(Task::getId).toList();
        long version = course.getVersion();
        var repeated = upload(csv);
        assertEquals(1, repeated.job().summary().unchangedCount());
        assertEquals(0, repeated.job().summary().addedCount());
        assertEquals(0, repeated.job().summary().changedCount());
        assertEquals(1, apply(repeated).job().result().get("unchangedCount").asInt());
        em.clear();
        assertEquals(taskIds, tasks.findAllLockedByCourseId(course.getId()).stream().map(Task::getId).toList());
        assertEquals(version, em.find(Course.class, course.getId()).getVersion());
    }

    // C05·T036: 빈 외부 키·잘못된 날짜는 각각 오류를 표시하고 정상 행도 함께 적용하지 않음
    // C05의 정상 행 적용 기대는 최신 전체 거부 정책에 따라 검증
    // 외부 키가 빈 줄, 날짜 형식이 틀린 줄이 섞인 CSV - 그 줄만 오류와 사유 표시, 나머지 줄은 적용 가능
    // 오류 줄이 1개 섞인 CSV 적용 - 오류 원인 표시, 전체 미등록
    @Test
    void C05_T036_mixedInvalidRowsRejectEntireImport() throws Exception {
        String good = "CSV-" + UUID.randomUUID();
        String csv = line(good, "정상 행", org, start, first.getEmail()) + "\n"
                + line("", "빈 외부 키", org, start, first.getEmail()) + "\n"
                + line("CSV-" + UUID.randomUUID(), "날짜 오류", org, start, first.getEmail())
                        .replace(start.toString(), "2027-02-30");
        var preview = upload(csv);
        assertEquals(2, preview.job().summary().errorRowCount());
        var rows = imports.rows(user(), preview.job().id(), 0, 20).items();
        assertEquals(CourseImportRow.Disposition.ADDED, rows.get(0).disposition());
        assertTrue(rows.get(1).errors().stream().anyMatch(issue -> issue.field().equals("external_key")));
        assertTrue(rows.get(2).errors().stream().anyMatch(issue -> issue.field().equals("start_date")));
        assertApplyConflict(preview);
        assertEquals(0L, em.createQuery("select count(c) from Course c where c.externalKey = :key", Long.class)
                .setParameter("key", good).getSingleResult());
        assertEquals(CourseImportJob.Status.PREVIEW, jobs.findById(Long.parseLong(preview.job().id())).orElseThrow().getStatus());
    }
}
