package com.team1.portal.acceptance.custom.task;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.repository.TaskIssueRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CustomTaskRecalculationPersistenceTest {

    @Autowired
    private EntityManager em;

    @Autowired
    private TaskGenerationService generation;

    @Autowired
    private TaskRecalculationService service;

    @Autowired
    private TaskRepository tasks;

    @Autowired
    private TaskIssueRepository issues;

    private Business business;
    private Area area;
    private Course course;
    private List<Task> original;

    // 독립된 사업·과정·템플릿만 생성하고 모든 데이터는 시험 트랜잭션에서 롤백
    @BeforeEach
    void setUp() {
        String key = UUID.randomUUID().toString();
        business = new Business("재계산 " + key, 0, true);
        area = new Area("recalc-" + key, "재계산 영역 " + key, 0, true, false);
        var org = new OrgUnit("재계산 조직 " + key, 0, true, false);
        em.persist(business);
        em.persist(area);
        em.persist(org);
        em.flush();
        em.persist(template("MONTH", ReferenceType.MONTH_END));
        course = new Course(business, org, new CreateCourseRequest(business.getId().toString(), "recalc-" + key,
                org.getId().toString(), "재계산 과정", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31),
                null, List.of()));
        em.persist(course);
        em.flush();
        generation.generate(course);
        original = tasks.findAllLockedByCourseId(course.getId());
    }

    // T011(알림 표시 제외): 월 종료일 축소 시 완료 기간을 보존하고 TODO 재구성·불일치 근거 저장
    @Test
    void T011_shorterCourseKeepsCompletedPeriodAndRecordsMismatch() {
        var completed = original.getLast();
        var removedTodo = original.get(1);
        completed.complete();
        em.flush();
        long version = completed.getVersion();
        var oldPeriodEnd = completed.getPeriodEnd();
        var oldDeadline = completed.getDeadlineAdjustment();
        course.changeSchedule(course.getStartDate(), LocalDate.of(2027, 2, 15));
        var result = service.recalculateSchedule(course.getId());
        em.clear();
        var saved = em.find(Task.class, completed.getId());
        assertEquals("DONE", saved.getStatus());
        assertEquals(version, saved.getVersion());
        assertEquals(oldPeriodEnd, saved.getPeriodEnd());
        assertEquals(oldDeadline, saved.getDeadlineAdjustment());
        assertTrue(em.find(Task.class, removedTodo.getId()).isSuperseded());
        assertTrue(tasks.findAllLockedByCourseId(course.getId()).stream()
                .filter(task -> "TODO".equals(task.getStatus()))
                .allMatch(task -> !task.getPeriodEnd().isAfter(LocalDate.of(2027, 2, 15))));
        assertEquals(1, result.mismatchCount());
        assertEquals(1, issues.findAllByTask_Course_IdAndIssueTypeAndDetectedScheduleRevision(
                course.getId(), TaskIssue.Type.SCHEDULE_MISMATCH, 2).size());
    }

    // 현재 사업의 유형별 템플릿을 준비
    private TaskTemplate template(String key, ReferenceType type) {
        return new TaskTemplate(business, area, new CreateTemplateRequest(business.getId().toString(),
                area.getId().toString(), key, "재계산 업무", "운영", type,
                type == ReferenceType.ALWAYS ? null : 0, null, null, null, null, null,
                type != ReferenceType.ALWAYS, 0, List.of(), List.of()));
    }
}
