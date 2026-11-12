package com.team1.portal.domain.course.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseHistoryRepository;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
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
class CourseHistoryPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private AuditLogRepository audits;

    @Autowired
    private CourseHistoryRepository history;

    @Autowired
    private CourseHistoryService service;

    @Autowired
    private ObjectMapper mapper;

    // 기존 CSV 작업의 과정별 값을 읽고 일정 중복·타 과정·신규 등록은 제외하며 최신 정보를 유지한다.
    @Test
    void combinesLegacyCsvAndDirectChangesWithoutDuplicates() {
        String key = UUID.randomUUID().toString();
        var business = new Business("통합 이력 " + key, 0, true);
        var org = new OrgUnit("통합 이력 조직 " + key, 0, true, false);
        var actor = new User(key + "@example.com", "현재 이름", UserStatus.ACTIVE, org);
        em.persist(business);
        em.persist(org);
        em.persist(actor);
        var course = new Course(business, org, new CreateCourseRequest(
                business.getId().toString(), key, org.getId().toString(), "과정",
                LocalDate.of(2030, 1, 1), LocalDate.of(2030, 2, 1), 20, List.of()
        ));
        em.persist(course);
        em.flush();
        long id = course.getId();
        Instant time = Instant.parse("2026-11-12T03:00:00Z");
        var info = audits.saveAndFlush(new AuditLog(actor, "COURSE_UPDATE", "COURSE", id,
                "{\"name\":\"전 이름\",\"capacity\":20}",
                "{\"details\":{\"name\":\"후 이름\",\"capacity\":20},\"actorRole\":\"ADMIN\"}", time));
        audits.saveAndFlush(new AuditLog(actor, "CSV_IMPORT", "COURSE", id,
                "{\"startDate\":\"2030-01-01\",\"endDate\":\"2030-02-01\"}",
                "{\"dates\":{\"startDate\":\"2030-01-02\",\"endDate\":\"2030-02-01\"},"
                        + "\"actorRole\":\"ADMIN\",\"importJobId\":\"99999\"}", time));
        var before = Map.of("id", Long.toString(id), "name", "후 이름", "capacity", 20, "startDate", "2030-01-01");
        var after = Map.of("id", Long.toString(id), "name", "CSV 이름", "capacity", 20, "startDate", "2030-01-02");
        var csv = audits.saveAndFlush(new AuditLog(actor, "COURSE_IMPORT_APPLY", "COURSE_IMPORT", 99999L, null,
                mapper.writeValueAsString(Map.of("actorRole", "ADMIN", "courses", List.of(
                        Map.of("before", before, "after", after),
                        Map.of("before", Map.of("id", "99999999", "name", "다른 과정"),
                                "after", Map.of("id", "99999999", "name", "타 과정 변경"))
                ))), time));
        // 신규 등록의 before=null은 기존 과정 변경 이력으로 만들지 않는다.
        var creation = new java.util.HashMap<String, Object>();
        creation.put("before", null);
        creation.put("after", after);
        audits.saveAndFlush(new AuditLog(actor, "COURSE_IMPORT_APPLY", "COURSE_IMPORT", 99998L, null,
                mapper.writeValueAsString(Map.of("actorRole", "ADMIN", "courses", List.of(creation))),
                time.plusSeconds(1)));
        // 작업 전체 감사가 없는 과거 일정 감사는 누락하지 않고 그대로 조회한다.
        var legacy = audits.saveAndFlush(new AuditLog(actor, "CSV_IMPORT", "COURSE", id,
                "{\"startDate\":\"2030-01-02\",\"endDate\":\"2030-02-01\"}",
                "{\"dates\":{\"startDate\":\"2030-01-02\",\"endDate\":\"2030-03-01\"},"
                        + "\"actorRole\":\"ADMIN\",\"importJobId\":\"99997\"}", time.plusSeconds(2)));

        assertEquals(3, history.count(id));
        assertEquals(List.of(legacy.getId().toString(), csv.getId().toString(), info.getId().toString()),
                history.find(id, 0, 20).stream().map(CourseHistoryRepository.Row::id).toList());
        var admin = new AuthResponse.UserInfo(actor.getId().toString(), actor.getEmail(), actor.getName(),
                UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
        var result = service.changes(admin, Long.toString(id), 1, 1);
        assertEquals(3, result.totalElements());
        assertEquals(time.plusSeconds(2), result.lastModifiedAt());
        assertEquals(actor.getId().toString(), result.lastModifiedBy().id());
        assertEquals("99999", result.items().getFirst().importJobId());
        assertEquals(List.of("name", "startDate"), result.items().getFirst().changes().stream()
                .map(com.team1.portal.domain.course.dto.CourseHistoryResponse.FieldChange::field).toList());
        var outside = service.changes(admin, Long.toString(id), 10, 1);
        assertTrue(outside.items().isEmpty());
        assertEquals(result.lastModifiedBy(), outside.lastModifiedBy());
        assertEquals(result.lastModifiedAt(), outside.lastModifiedAt());
    }
}
