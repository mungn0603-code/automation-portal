package com.team1.portal.acceptance.custom.course;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.course.repository.CourseImportJobRepository;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CustomCourseImportPersistenceTest {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private CourseImportJobRepository jobs;

    @Autowired
    private ObjectMapper mapper;

    private Business business;
    private User actor;
    private final Instant createdAt = Instant.parse("2026-11-09T01:00:00Z");

    // 시험마다 독립된 참조만 만들고 트랜잭션 롤백으로 운영 원본과 격리
    @BeforeEach
    void setUp() {
        String key = UUID.randomUUID().toString();
        business = new Business("CSV 저장 " + key, 0, true);
        actor = new User(key + "@example.com", "가져오기 관리자", UserStatus.ACTIVE, null);
        entityManager.persist(business);
        entityManager.persist(actor);
        entityManager.flush();
    }

    // T021(저장 기반 부분): 누락 과정 안내를 보존하고 미리보기 저장·취소로 기존 과정을 삭제하지 않음
    // 이전 파일에 있던 과정이 이번 파일에 없음 - 과정을 지우지 않고 미리보기에 '이번 파일에 없음' 표시 (과정별 삭제는 별도 기능)
    @Test
    void T021_missingCourseSnapshotSurvivesPreviewCancellationWithoutDeletingCourse() {
        var org = new OrgUnit("누락 과정 조직 " + UUID.randomUUID(), 0, true, false);
        entityManager.persist(org);
        var course = new Course(business, org, new CreateCourseRequest(
                business.getId().toString(), "CSV-MISSING-" + UUID.randomUUID(), org.getId().toString(),
                "이번 파일에 없는 과정", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31), null, List.of()
        ));
        entityManager.persist(course);
        entityManager.flush();
        long courseVersion = course.getVersion();
        String missing = mapper.writeValueAsString(List.of(Map.of(
                "id", course.getId().toString(), "externalKey", course.getExternalKey(), "name", course.getName()
        )));
        var job = jobs.saveAndFlush(new CourseImportJob(
                business, actor, "courses.csv", "{\"totalRowCount\":1,\"missingCourseCount\":1}",
                "{}", missing, List.of(), createdAt
        ));
        entityManager.clear();

        var saved = jobs.findLockedById(job.getId()).orElseThrow();
        var storedMissing = mapper.readTree(saved.getMissingCourses()).get(0);
        assertEquals(course.getId().toString(), storedMissing.get("id").asString());
        assertEquals(course.getExternalKey(), storedMissing.get("externalKey").asString());
        assertEquals(course.getName(), storedMissing.get("name").asString());
        saved.cancel(0, actor, createdAt.plusSeconds(10));
        entityManager.flush();
        entityManager.clear();

        var cancelled = jobs.findById(job.getId()).orElseThrow();
        assertEquals(CourseImportJob.Status.CANCELLED, cancelled.getStatus());
        assertEquals(mapper.readTree(missing), mapper.readTree(cancelled.getMissingCourses()));
        assertEquals(actor.getId(), cancelled.getCancelledBy().getId());
        assertEquals(1, cancelled.getVersion());
        var retained = entityManager.find(Course.class, course.getId());
        assertNotNull(retained);
        assertNull(retained.getDeletedAt());
        assertEquals(courseVersion, retained.getVersion());
        assertEquals(course.getStartDate(), retained.getStartDate());
        assertEquals(course.getEndDate(), retained.getEndDate());
    }
}
