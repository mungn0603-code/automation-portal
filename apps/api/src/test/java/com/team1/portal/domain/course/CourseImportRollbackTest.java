package com.team1.portal.domain.course;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.entity.CourseImportJob;
import com.team1.portal.domain.course.repository.CourseImportJobRepository;
import com.team1.portal.domain.course.service.CourseImportService;
import com.team1.portal.domain.course.service.CourseImportWriter;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class CourseImportRollbackTest {
    @Autowired
    private PlatformTransactionManager transactions;

    @Autowired
    private EntityManager em;

    @Autowired
    private CourseImportService imports;

    @Autowired
    private CourseImportWriter writer;

    @Autowired
    private CourseImportJobRepository jobs;

    // 과정 삽입 뒤 감사 FK 실패를 발생시켜 트랜잭션 종료 후 부분 저장이 없는지 확인
    @Test
    void rollsBackCourseAndJobWhenLateAuditFails() {
        String key = "rollback-" + UUID.randomUUID();
        var jobId = new AtomicLong();
        var transaction = new TransactionTemplate(transactions);
        var failure = assertThrows(RuntimeException.class, () -> transaction.executeWithoutResult(status -> {
            var business = new Business(key, 0, true);
            var org = new OrgUnit(key, 0, true, false);
            var admin = new User(key + "@example.com", "관리자", UserStatus.ACTIVE, null);
            em.persist(business);
            em.persist(org);
            em.persist(admin);
            em.flush();
            var user = new AuthResponse.UserInfo(admin.getId().toString(), admin.getEmail(), admin.getName(),
                    UserStatus.ACTIVE, null, List.of(), List.of(new AuthResponse.RoleInfo(
                    UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
            String csv = "external_key,business,name,start_date,end_date,org_unit\n"
                    + key + "," + key + ",롤백 과정,2027-01-01,2027-03-31," + key + "\n";
            var response = imports.upload(user, business.getId().toString(), "true", new MockMultipartFile(
                    "file", "courses.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8)));
            jobId.set(Long.parseLong(response.job().id()));
            CourseImportJob job = jobs.findLockedById(jobId.get()).orElseThrow();
            var verified = imports.revalidate(job);
            // 실제 API는 정상 actor만 전달하며 여기서는 저장 후반 실패를 검증하기 위해 존재하지 않는 참조 사용
            var missingActor = new User("missing@example.com", "없는 감사 사용자", UserStatus.ACTIVE, null);
            ReflectionTestUtils.setField(missingActor, "id", Long.MIN_VALUE);
            writer.write(job, verified, missingActor);
            fail("감사 외래 키 실패가 발생해야 합니다.");
        }));
        boolean auditForeignKey = false;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException violation
                    && "23503".equals(violation.getSQLState())) {
                auditForeignKey = true;
            }
        }
        assertTrue(auditForeignKey, "검증 오류가 아니라 저장 후반의 외래 키 실패여야 합니다.");
        assertTrue(jobId.get() > 0, "미리보기 저장 이후 단계까지 진행해야 합니다.");
        transaction.executeWithoutResult(status -> {
            assertTrue(jobs.findById(jobId.get()).isEmpty());
            assertEquals(0L, em.createQuery("select count(c) from Course c where c.externalKey = :key", Long.class)
                    .setParameter("key", key).getSingleResult());
            assertEquals(0L, em.createQuery("select count(b) from Business b where b.name = :key", Long.class)
                    .setParameter("key", key).getSingleResult());
        });
    }
}
