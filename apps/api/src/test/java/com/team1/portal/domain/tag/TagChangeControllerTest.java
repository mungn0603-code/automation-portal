package com.team1.portal.domain.tag;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.tag.controller.TagController;
import com.team1.portal.domain.tag.entity.TemplateTag;
import com.team1.portal.domain.tag.repository.TagRepository;
import com.team1.portal.domain.tag.service.TagChangeService;
import com.team1.portal.domain.tag.service.TagService;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TagChangeControllerTest {
    private final TagRepository tags = mock(TagRepository.class);
    private final TemplateManagementLock changes = mock(TemplateManagementLock.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final TaskTemplateRepository templates = mock(TaskTemplateRepository.class);
    private final TaskRecalculationService recalculation = mock(TaskRecalculationService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private TemplateTag tag;
    private MockMvc mvc;

    // 실제 입력 검증·이름 변경 로직을 연결하고 DB 잠금과 저장소만 대체한다.
    @BeforeEach
    void setUp() {
        tag = BeanUtils.instantiateClass(TemplateTag.class);
        var business = new Business("사업", 0, true);
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(tag, "id", 7L);
        ReflectionTestUtils.setField(tag, "business", business);
        ReflectionTestUtils.setField(tag, "name", "정산");
        when(tags.findBusinessId(7L)).thenReturn(Optional.of(1L));
        when(tags.findLocked(7L)).thenReturn(Optional.of(tag));
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));
        doAnswer(call -> {
            ReflectionTestUtils.setField(tag, "version", tag.getVersion() + 1);
            return null;
        }).when(tags).flush();
        var service = new TagChangeService(tags, changes, courses, templates, recalculation, users, audits,
                new ObjectMapper(), Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new TagController(mock(TagService.class), service))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN, UserStatus.ACTIVE)));
    }

    // 과정→템플릿→태그 순으로 잠근 뒤 이름·업무 반영·감사를 함께 반환한다.
    @Test
    void renamesTagAndRecalculatesLinkedTemplatesInLockOrder() throws Exception {
        var course = mock(Course.class);
        var first = mock(TaskTemplate.class);
        var second = mock(TaskTemplate.class);
        when(course.getId()).thenReturn(9L);
        when(tags.linkedTemplateIds(7L)).thenReturn(List.of(11L, 12L));
        when(courses.findAllLockedByBusinessId(1L)).thenReturn(List.of(course));
        when(templates.findLockedById(11L)).thenReturn(Optional.of(first));
        when(templates.findLockedById(12L)).thenReturn(Optional.of(second));
        when(recalculation.recalculateTemplate(eq(9L), any()))
                .thenReturn(new TaskRecalculationService.Result(1, 0, 0, 0, 1, 1));
        mvc.perform(patch("/api/admin/tags/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":0,\"name\":\" 정산 수정 \"}"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.tag.name").value("정산 수정"))
                .andExpect(jsonPath("$.tag.version").value(1))
                .andExpect(jsonPath("$.tag.isActive").value(true))
                .andExpect(jsonPath("$.recalculation.updatedTaskCount").value(2))
                .andExpect(jsonPath("$.recalculation.mismatchCount").value(2));
        var order = inOrder(changes, tags, courses, templates);
        order.verify(changes).forChange();
        order.verify(tags).findBusinessId(7L);
        order.verify(tags).linkedTemplateIds(7L);
        order.verify(courses).findAllLockedByBusinessId(1L);
        order.verify(templates).findLockedById(11L);
        order.verify(templates).findLockedById(12L);
        order.verify(tags).findLocked(7L);
        order.verify(tags).flush();
        verify(first).recordTagRename();
        verify(second).recordTagRename();
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(audit.capture());
        assertEquals("TAG", audit.getValue().getTargetType());
        assertEquals(7L, audit.getValue().getTargetId());
        assertEquals(Instant.EPOCH, audit.getValue().getCreatedAt());
    }

    // 상태만 바꾸면 기존 연결·업무는 유지하고 재활성화에도 버전·감사를 적용한다.
    @Test
    void deactivatesAndReactivatesWithoutRecalculatingExistingTasks() throws Exception {
        for (int version = 0; version < 2; version++) {
            mvc.perform(patch("/api/admin/tags/7").header("Origin", "http://localhost:5173")
                            .contentType("application/json")
                            .content("{\"version\":" + version + ",\"isActive\":" + (version == 1) + "}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.tag.version").value(version + 1))
                    .andExpect(jsonPath("$.tag.isActive").value(version == 1))
                    .andExpect(jsonPath("$.recalculation.updatedTaskCount").value(0));
        }
        verifyNoInteractions(courses, templates, recalculation);
        verify(audits, times(2)).saveAndFlush(any());
    }

    // 같은 이름·상태를 다시 보내도 버전·감사를 늘리지 않는다.
    @Test
    void skipsUnchangedSettings() throws Exception {
        mvc.perform(patch("/api/admin/tags/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":0,\"name\":\" 정산 \",\"isActive\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tag.version").value(0));
        verify(tags, never()).flush();
        verifyNoInteractions(audits, recalculation);
    }

    // 오래된 버전은 실제 값을 변경하거나 성공 감사를 남기기 전에 거부한다.
    @Test
    void rejectsStaleVersion() throws Exception {
        mvc.perform(patch("/api/admin/tags/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":1,\"name\":\"변경\"}"))
                .andExpect(status().isConflict());
        assertEquals("정산", tag.getName());
        verify(tags, never()).flush();
        verifyNoInteractions(audits, recalculation);
    }

    // 사전 조회 뒤 이름 등록 경합이 발생해도 고유 제약 오류를 409로 반환한다.
    @Test
    void mapsDuplicateNameRaceToConflict() throws Exception {
        doThrow(new DataIntegrityViolationException("duplicate", new ConstraintViolationException(
                "duplicate", new SQLException("duplicate", "23505"), "tags_business_id_name_key")))
                .when(tags).flush();
        mvc.perform(patch("/api/admin/tags/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":0,\"name\":\"중복\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        verifyNoInteractions(audits, recalculation);
    }

    // 입력 생략·명시적 null·오타·잘못된 버전을 저장소 접근 전에 거부한다.
    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"version\":-1,\"name\":\"변경\"}", "{\"version\":0}",
            "{\"version\":0,\"name\":null}", "{\"version\":0,\"isActive\":null}",
            "{\"version\":0,\"businessId\":\"2\"}"})
    void rejectsInvalidPatch(String json) throws Exception {
        mvc.perform(patch("/api/admin/tags/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content(json))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(tags, changes, audits);
    }

    // 수정 이름도 공백 정리 후 동일한 길이 경계를 적용한다.
    @ParameterizedTest
    @CsvSource({"0,400", "1,200", "50,200", "51,400"})
    void validatesRenamedNameLength(int length, int expected) throws Exception {
        mvc.perform(patch("/api/admin/tags/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":0,\"name\":\" " + "가".repeat(length) + " \"}"))
                .andExpect(status().is(expected));
        if (expected == 400) {
            verifyNoInteractions(tags, changes, audits);
        }
    }

    // 관리자 열람 전용을 포함한 다른 역할은 수정도 할 수 없다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"ASSIGNEE", "LEADER", "VIEWER"})
    void rejectsNonAdmin(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(role, UserStatus.ACTIVE)));
        mvc.perform(patch("/api/admin/tags/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":0,\"isActive\":false}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(tags, changes, audits);
    }

    // 실제 계정 상태를 바꿔 인증·승인 거부도 수정 전에 적용되는지 확인한다.
    @ParameterizedTest
    @EnumSource(value = UserStatus.class, names = {"PENDING", "INACTIVE"})
    void rejectsInactiveAccounts(UserStatus status) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN, status)));
        mvc.perform(patch("/api/admin/tags/7").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"version\":0,\"isActive\":false}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(tags, changes, audits);
    }

    // 역할·계정 상태만 바꾸어 같은 요청의 관리 권한을 비교한다.
    private AuthResponse.UserInfo user(UserRoleType role, UserStatus status) {
        return new AuthResponse.UserInfo("1", "tag-test@example.com", "시험 관리자", status, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                        role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null)));
    }
}
