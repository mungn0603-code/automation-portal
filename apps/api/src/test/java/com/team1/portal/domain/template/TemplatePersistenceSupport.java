package com.team1.portal.domain.template;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.service.AuthUserService;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.service.TaskGenerationService;
import com.team1.portal.domain.task.service.TaskReadService;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.dto.UpdateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.service.TaskTemplateService;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// 템플릿 통합 시험의 실제 권한·업무 생성·독립 DB 준비만 공유하며 테스트는 선언하지 않는다.
public abstract class TemplatePersistenceSupport {
    @Autowired
    protected EntityManager em;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected TaskTemplateService service;

    @Autowired
    protected AuthUserService auth;

    @Autowired
    protected ObjectMapper mapper;

    @Autowired
    protected Clock clock;

    @Autowired
    protected TaskGenerationService generation;

    @Autowired
    protected TaskReadService taskReads;

    // 해당 템플릿의 실제 변경 감사 수 조회
    protected long auditCount(long templateId) {
        return em.createQuery("select count(a) from AuditLog a where a.targetType = 'TEMPLATE' and a.targetId = :id",
                Long.class).setParameter("id", templateId).getSingleResult();
    }

    // 실제 JSON 역직렬화로 생략과 null을 구분한 수정 입력 준비
    protected UpdateTemplateRequest request(String json) {
        return mapper.readValue(json, UpdateTemplateRequest.class);
    }

    // 서로 다른 테스트의 사업·영역·관리자를 독립적으로 준비
    protected Fixture fixture() {
        String key = "template-" + UUID.randomUUID();
        var business = new Business(key, 0, true);
        var area = new Area(key, key, 0, true, false);
        var org = new OrgUnit(key, 0, true, false);
        var user = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, org);
        for (var value : List.of(business, area, org, user)) {
            em.persist(value);
        }
        em.persist(new UserRole(user, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        em.flush();
        return new Fixture(business, area, org, user, auth.currentUser(user.getId()).user());
    }

    // 필요한 기준 종류의 템플릿만 해당 사업에 저장
    protected TaskTemplate template(Fixture fixture, ReferenceType type) {
        var template = new TaskTemplate(fixture.business(), fixture.area(), new CreateTemplateRequest(
                fixture.business().getId().toString(), fixture.area().getId().toString(), "T1", "업무", null,
                type, type == ReferenceType.ALWAYS ? null : 0, null, null, null, null, null,
                type != ReferenceType.ALWAYS, 0, null, null
        ));
        em.persist(template);
        return template;
    }

    // 종료·진행·보관 여부를 따로 설정할 독립 과정 준비
    protected Course course(Fixture fixture, LocalDate start, LocalDate end) {
        var course = new Course(fixture.business(), fixture.org(), new CreateCourseRequest(
                fixture.business().getId().toString(), UUID.randomUUID().toString(), fixture.org().getId().toString(),
                "과정", start, end, null, List.of()
        ));
        em.persist(course);
        return course;
    }

    // 생성 시 스냅샷을 실제 계산 결과로 준비
    protected Task task(Course course, TaskTemplate template) {
        generation.generate(course);
        return em.createQuery("select t from Task t where t.course.id = :courseId and t.template.id = :templateId", Task.class)
                .setParameter("courseId", course.getId()).setParameter("templateId", template.getId()).getSingleResult();
    }

    protected record Fixture(
            Business business, // 고유 사업

            Area area, // 활성 영역

            OrgUnit org, // 과정 소속 조직

            User user, // 감사·메모를 남길 관리자

            AuthResponse.UserInfo actor // 실제 인증 서비스로 읽은 관리자 권한
    ) {
    }
}
