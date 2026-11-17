package com.team1.portal.domain.template.service;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.tag.repository.TagRepository;
import com.team1.portal.domain.tag.entity.TemplateTag;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.*;
import jakarta.validation.Validator;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskTemplateServiceTest {
    private final TagRepository tags = mock(TagRepository.class);
    private final com.team1.portal.domain.document.repository.DocumentRepository documents =
            mock(com.team1.portal.domain.document.repository.DocumentRepository.class);
    private final TaskTemplateRepository templates = mock(TaskTemplateRepository.class);
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final TaskTemplateService service = new TaskTemplateService(
            templates, businesses, areas, mock(CourseRepository.class), mock(TaskRecalculationService.class),
            mock(UserRepository.class), mock(AuditLogRepository.class), mock(Validator.class),
            mock(ObjectMapper.class), Clock.systemUTC(), mock(TemplateManagementLock.class), documents, tags
    );
    private Business business;
    private Area area;

    @BeforeEach
    void setUp() {
        business = new Business("사업 1", 0, true);
        area = new Area("AREA1", "영역 1", 0, true, false);
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(area, "id", 2L);
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        when(areas.findById(2L)).thenReturn(Optional.of(area));
        when(templates.saveAndFlush(any())).thenAnswer(invocation -> {
            TaskTemplate template = invocation.getArgument(0);
            ReflectionTestUtils.setField(template, "id", 11L);
            return template;
        });
    }

    // 관리자 외 역할은 등록·목록·상세 모두 거부
    @Test
    void nonAdminCannotUseTemplateApis() {
        for (var role : List.of(UserRoleType.ASSIGNEE, UserRoleType.LEADER, UserRoleType.VIEWER)) {
            assertCode(ErrorCode.ACCESS_DENIED, () -> service.create(user(role), request(ReferenceType.COURSE_START, 0, null, null, false)));
            assertCode(ErrorCode.ACCESS_DENIED, () -> service.list(user(role), "1", "active", 0, 20));
            assertCode(ErrorCode.ACCESS_DENIED, () -> service.detail(user(role), "11"));
        }
        verifyNoInteractions(templates);
    }

    // 기본 오프셋 0과 서버 기본값·문자열 정규화 보존
    @Test
    void createsTemplateWithDefaults() {
        var result = service.create(user(UserRoleType.ADMIN), request(ReferenceType.COURSE_START, 0, null, null, false)).template();
        assertEquals("11", result.id());
        assertEquals("T1", result.templateKey());
        assertEquals("업무", result.title());
        assertNull(result.phase());
        assertEquals(0, result.defaultOffsetDays());
        assertEquals(1, result.revision());
        assertEquals(0, result.version());
        assertTrue(result.isActive());
        assertFalse(result.requiresReview());
    }

    // 템플릿 등록 시 같은 사업의 태그와 공개 문서 ID를 함께 저장하고 응답에 반환한다.
    @Test
    void createsTemplateWithVisibleDocumentLinks() {
        when(documents.visibleTitles(1L, List.of(7L), true)).thenReturn(java.util.Map.of(7L, "안내 문서"));
        var tag = mock(TemplateTag.class);
        when(tag.getId()).thenReturn(31L);
        when(tag.isActive()).thenReturn(true);
        when(tags.findForBusiness(1L, List.of(31L))).thenReturn(List.of(tag));
        var input = new CreateTemplateRequest(
                "1", "2", "T-DOC", "문서 업무", null, ReferenceType.COURSE_START,
                0, null, null, null, null, null, false, 0, List.of("31"), List.of("7")
        );
        var result = service.create(user(UserRoleType.ADMIN), input).template();
        assertEquals(List.of("31"), result.tagIds());
        assertEquals(List.of("7"), result.documentIds());
        verify(documents).visibleTitles(1L, List.of(7L), true);
    }

    // 기본값 없이 장단기 음수·양수 오프셋을 함께 지정 가능
    @Test
    void allowsCompleteConditionalOffsets() {
        var result = service.create(user(UserRoleType.ADMIN), request(ReferenceType.MONTH_END, null, -7, 3, true)).template();
        assertEquals(-7, result.longOffsetDays());
        assertEquals(3, result.shortOffsetDays());
    }

    // 한쪽 조건값만 있고 기본값도 없으면 저장하지 않음
    @Test
    void rejectsIncompleteOffsets() {
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.create(user(UserRoleType.ADMIN),
                request(ReferenceType.COURSE_END, null, -7, null, false)));
        verify(templates, never()).saveAndFlush(any());
    }

    // 상시 업무는 마감 오프셋·확인 없이만 등록
    @Test
    void alwaysRejectsOffsetsAndReview() {
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.create(user(UserRoleType.ADMIN), request(ReferenceType.ALWAYS, 0, null, null, false)));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.create(user(UserRoleType.ADMIN), request(ReferenceType.ALWAYS, null, null, null, true)));
        assertEquals(ReferenceType.ALWAYS, service.create(user(UserRoleType.ADMIN), request(ReferenceType.ALWAYS, null, null, null, false)).template().referenceType());
    }

    // 없는 사업·비활성 영역은 필드 오류로 반환
    @Test
    void rejectsUnavailableReferences() {
        when(businesses.findById(1L)).thenReturn(Optional.empty());
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.create(user(UserRoleType.ADMIN), request(ReferenceType.COURSE_START, 0, null, null, false)));
        when(businesses.findById(1L)).thenReturn(Optional.of(business));
        ReflectionTestUtils.setField(area, "active", false);
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.create(user(UserRoleType.ADMIN), request(ReferenceType.COURSE_START, 0, null, null, false)));
        verify(templates, never()).saveAndFlush(any());
    }

    // 같은 사업의 정규화된 키 중복은 저장 전 차단
    @Test
    void rejectsDuplicateKey() {
        when(templates.existsByBusiness_IdAndTemplateKey(1L, "T1")).thenReturn(true);
        assertCode(ErrorCode.CONFLICT, () -> service.create(user(UserRoleType.ADMIN), request(ReferenceType.COURSE_START, 0, null, null, false)));
        verify(templates, never()).saveAndFlush(any());
    }

    // 동시 등록의 DB 고유 제약 위반도 409로 변환
    @Test
    void concurrentDuplicateIsConflict() {
        doThrow(new DataIntegrityViolationException("duplicate",
                new ConstraintViolationException("duplicate", new SQLException("duplicate", "23505"),
                        "task_templates_business_id_template_key_key"))).when(templates).saveAndFlush(any());
        assertCode(ErrorCode.CONFLICT, () -> service.create(user(UserRoleType.ADMIN), request(ReferenceType.COURSE_START, 0, null, null, false)));
    }

    // 활성·비활성·전체 상태별 목록도 sortOrder·id 정렬과 페이지 집계를 유지
    @ParameterizedTest
    @ValueSource(strings = {"active", "inactive", "all"})
    void returnsOrderedPage(String state) {
        when(businesses.existsById(1L)).thenReturn(true);
        org.mockito.stubbing.Answer<org.springframework.data.domain.Page<TaskTemplate>> answer = invocation -> {
            Pageable pageable = invocation.getArgument(1);
            assertNotNull(pageable.getSort().getOrderFor("sortOrder"));
            assertNotNull(pageable.getSort().getOrderFor("id"));
            return new PageImpl<TaskTemplate>(List.of(), pageable, 0);
        };
        switch (state) {
            case "active" -> when(templates.findAllByBusiness_IdAndActiveTrue(eq(1L), any())).thenAnswer(answer);
            case "inactive" -> when(templates.findAllByBusiness_IdAndActiveFalse(eq(1L), any())).thenAnswer(answer);
            default -> when(templates.findAllByBusiness_Id(eq(1L), any())).thenAnswer(answer);
        }
        var result = service.list(user(UserRoleType.ADMIN), "1", state, 0, 20);
        assertTrue(result.items().isEmpty());
        assertEquals(0, result.totalElements());
    }

    // 잘못된 페이지와 Long 범위 밖 ID를 필드 오류로 처리
    @Test
    void rejectsInvalidPageAndId() {
        assertCode(ErrorCode.VALIDATION_ERROR,
                () -> service.list(user(UserRoleType.ADMIN), "1", "unknown", 0, 20));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.list(user(UserRoleType.ADMIN), "1", "active", -1, 20));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.list(user(UserRoleType.ADMIN), "1", "active", 0, 101));
        assertCode(ErrorCode.VALIDATION_ERROR, () ->
                service.list(user(UserRoleType.ADMIN), "1", "active", Integer.MAX_VALUE, 100));
        assertCode(ErrorCode.VALIDATION_ERROR, () -> service.detail(user(UserRoleType.ADMIN), "999999999999999999999"));
    }

    // 비활성 템플릿도 설정과 현재 버전을 조회할 수 있으며 관리자 권한은 유지
    @Test
    void readsInactiveTemplateDetails() {
        var template = new TaskTemplate(business, area, request(ReferenceType.COURSE_START, 0, null, null, false));
        ReflectionTestUtils.setField(template, "id", 11L);
        ReflectionTestUtils.setField(template, "active", false);
        when(templates.findById(11L)).thenReturn(Optional.of(template));
        var result = service.detail(user(UserRoleType.ADMIN), "11").template();
        assertEquals("11", result.id());
        assertFalse(result.isActive());
        assertEquals(0, result.version());
        assertCode(ErrorCode.ACCESS_DENIED, () -> service.detail(user(UserRoleType.LEADER), "11"));
    }

    // 없는 상세는 404이며 조회 권한을 먼저 검사
    @Test
    void missingDetailIsNotFound() {
        assertCode(ErrorCode.NOT_FOUND, () -> service.detail(user(UserRoleType.ADMIN), "11"));
    }

    private static CreateTemplateRequest request(ReferenceType type, Integer base, Integer longer, Integer shorter, boolean review) {
        return new CreateTemplateRequest("1", "2", " T1 ", " 업무 ", " ", type,
                base, longer, shorter, null, null, null, review, null, List.of(), List.of());
    }

    public static AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo("3", "test@example.com", "사용자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null)));
    }

    private static void assertCode(ErrorCode code, Runnable call) {
        assertEquals(code, assertThrows(BusinessException.class, call::run).getErrorCode());
    }
}
