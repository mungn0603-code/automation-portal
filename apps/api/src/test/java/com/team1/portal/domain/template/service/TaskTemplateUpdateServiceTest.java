package com.team1.portal.domain.template.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.tag.repository.TagRepository;
import com.team1.portal.domain.tag.entity.TemplateTag;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.task.service.TaskRecalculationService;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.dto.TemplateResponse;
import com.team1.portal.domain.template.dto.UpdateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.domain.template.repository.TemplateManagementLock;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskTemplateUpdateServiceTest {
    private static final ValidatorFactory VALIDATORS = Validation.buildDefaultValidatorFactory();
    private final TagRepository tags = mock(TagRepository.class);
    private final com.team1.portal.domain.document.repository.DocumentRepository documents =
            mock(com.team1.portal.domain.document.repository.DocumentRepository.class);
    private final TaskTemplateRepository templates = mock(TaskTemplateRepository.class);
    private final CourseRepository courses = mock(CourseRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final TaskRecalculationService recalculation = mock(TaskRecalculationService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final TemplateManagementLock changes = mock(TemplateManagementLock.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Instant now = Instant.parse("2026-11-16T01:00:00Z");
    private final TaskTemplateService service = new TaskTemplateService(
            templates, mock(BusinessRepository.class), areas, courses, recalculation, users, audits,
            VALIDATORS.getValidator(), mapper, Clock.fixed(now, ZoneOffset.UTC), changes, documents, tags
    );
    private TaskTemplate template;

    // 검증기는 클래스 종료 시 닫음
    @AfterAll
    static void closeValidators() {
        VALIDATORS.close();
    }

    // 잠금·저장소는 대체하고 입력 병합·엔티티 변경·감사 JSON은 실제 구현 사용
    @BeforeEach
    void setUp() {
        var business = new Business("사업", 0, true);
        var area = new Area("AREA", "영역", 0, true, false);
        ReflectionTestUtils.setField(business, "id", 1L);
        ReflectionTestUtils.setField(area, "id", 1L);
        template = new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "1", "T1", "업무", null, ReferenceType.COURSE_START,
                0, null, null, null, null, null, true, 0, null, null
        ));
        ReflectionTestUtils.setField(template, "id", 11L);
        when(templates.findBusinessId(11L)).thenReturn(Optional.of(1L));
        when(templates.findLockedById(11L)).thenReturn(Optional.of(template));
        when(users.findById(3L)).thenReturn(Optional.of(new User("admin@example.com", "관리자", UserStatus.ACTIVE, null)));
        doAnswer(invocation -> {
            ReflectionTestUtils.setField(template, "version", template.getVersion() + 1);
            return null;
        }).when(templates).flush();
    }

    // 공유 생성 잠금과 과정 잠금 뒤 템플릿을 변경하며 flush된 버전으로 재계산·감사를 남김
    @Test
    void updatesAndAuditsAllTargetCoursesInLockOrder() {
        var first = mock(Course.class);
        var second = mock(Course.class);
        when(first.getId()).thenReturn(7L);
        when(second.getId()).thenReturn(8L);
        when(courses.findAllLockedByBusinessId(1L)).thenReturn(List.of(first, second));
        when(recalculation.recalculateTemplate(7L, template))
                .thenReturn(new TaskRecalculationService.Result(2, 1, 0, 0, 1, 1));
        when(recalculation.recalculateTemplate(8L, template))
                .thenReturn(new TaskRecalculationService.Result(1, 1, 1, 0, 0, 0));
        var nextArea = new Area("NEXT", "새 영역", 0, true, false);
        ReflectionTestUtils.setField(nextArea, "id", 2L);
        when(areas.findById(2L)).thenReturn(Optional.of(nextArea));
        var result = service.update(user(UserRoleType.ADMIN), "11", request("""
                {"version":0,"title":"변경 업무","areaId":"2","defaultOffsetDays":3}
                """));

        assertEquals("변경 업무", result.template().title());
        assertEquals("2", result.template().areaId());
        assertEquals(1, result.template().version());
        assertEquals(2, result.template().revision());
        assertEquals(new TemplateResponse.Recalculation(3, 2, 1, 0, 1, 1), result.recalculation());
        var order = inOrder(changes, templates, courses, recalculation, audits);
        order.verify(changes).forChange();
        order.verify(templates).findBusinessId(11L);
        order.verify(courses).findAllLockedByBusinessId(1L);
        order.verify(templates).findLockedById(11L);
        order.verify(templates).flush();
        order.verify(recalculation).recalculateTemplate(7L, template);
        order.verify(recalculation).recalculateTemplate(8L, template);
        order.verify(audits).saveAndFlush(any());
        var capture = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(capture.capture());
        var audit = capture.getValue();
        assertEquals("TEMPLATE_UPDATE", audit.getAction());
        assertEquals("TEMPLATE", audit.getTargetType());
        assertEquals(11L, audit.getTargetId());
        assertEquals(now, audit.getCreatedAt());
        assertEquals("업무", mapper.readTree(audit.getBeforeData()).get("title").asString());
        var after = mapper.readTree(audit.getAfterData());
        assertEquals(1, after.get("template").get("version").asLong());
        assertEquals(3, after.get("recalculation").get("updatedTaskCount").asInt());
        assertEquals("ADMIN", after.get("actorRole").asString());
    }

    // 같은 값은 버전·개정·업무·감사를 유지하지만 오래된 버전은 같은 값이어도 거부
    @Test
    void noOpPreservesVersionsButStillChecksExpectedVersion() {
        template.getDocumentIds().add(2L);
        var result = service.update(user(UserRoleType.ADMIN), "11",
                request("{\"version\":0,\"title\":\"  업무  \"}"));
        assertEquals(List.of("2"), result.template().documentIds());
        assertEquals(0, result.template().version());
        assertEquals(1, result.template().revision());
        assertEquals(new TemplateResponse.Recalculation(0, 0, 0, 0, 0, 0), result.recalculation());
        assertEquals(ErrorCode.CONFLICT, assertThrows(BusinessException.class,
                () -> service.update(user(UserRoleType.ADMIN), "11",
                        request("{\"version\":1,\"title\":\"업무\"}"))).getErrorCode());
        verify(templates, never()).flush();
        verifyNoInteractions(recalculation, audits, users, documents);
    }

    // 관리자 외 역할은 생성·과정·템플릿 잠금 전에 수정 거부
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"ASSIGNEE", "LEADER", "VIEWER"})
    void rejectsNonAdministratorsBeforeLocks(UserRoleType role) {
        assertEquals(ErrorCode.ACCESS_DENIED, assertThrows(BusinessException.class,
                () -> service.update(user(role), "11", request("{\"version\":0,\"title\":\"변경\"}")))
                .getErrorCode());
        verifyNoInteractions(changes, templates, courses, recalculation, audits);
    }

    // 빈 변경·최종 오프셋 오류는 저장 전에 거부
    @ParameterizedTest
    @ValueSource(strings = {"{\"version\":0}", "{\"version\":0,\"defaultOffsetDays\":null}",
            "{\"version\":0,\"referenceType\":\"ALWAYS\"}",
            "{\"version\":0,\"referenceType\":\"ALWAYS\",\"defaultOffsetDays\":null}"})
    void rejectsInvalidFinalSettings(String json) {
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(BusinessException.class,
                () -> service.update(user(UserRoleType.ADMIN), "11", request(json))).getErrorCode());
        assertEquals(1, template.getRevision());
        verify(templates, never()).flush();
        verifyNoInteractions(recalculation, audits);
    }

    // 기준 종류 변경도 현재 버전 검사 후 업무 재계산과 감사에 함께 반영한다.
    @ParameterizedTest
    @EnumSource(value = ReferenceType.class, names = {"COURSE_END", "MONTH_END", "ALWAYS"})
    void changesReferenceTypeAndRecalculatesTargetCourses(ReferenceType nextType) {
        var course = mock(Course.class);
        when(course.getId()).thenReturn(7L);
        when(courses.findAllLockedByBusinessId(1L)).thenReturn(List.of(course));
        when(recalculation.recalculateTemplate(7L, template))
                .thenReturn(new TaskRecalculationService.Result(0, 0, 1, 1, 1, 1));
        var result = service.update(user(UserRoleType.ADMIN), "11", request("""
                {"version":0,"referenceType":"%s","defaultOffsetDays":%s,
                 "longOffsetDays":null,"shortOffsetDays":null,"requiresReview":%s}
                """.formatted(nextType, nextType == ReferenceType.ALWAYS ? "null" : "0",
                nextType != ReferenceType.ALWAYS)));
        assertEquals(nextType, result.template().referenceType());
        assertEquals(1, result.template().version());
        assertEquals(2, result.template().revision());
        assertEquals(1, result.recalculation().createdTaskCount());
        verify(recalculation).recalculateTemplate(7L, template);
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).saveAndFlush(audit.capture());
        assertEquals("TEMPLATE_UPDATE", audit.getValue().getAction());
        assertTrue(audit.getValue().getBeforeData().contains("COURSE_START"));
        assertTrue(audit.getValue().getAfterData().contains(nextType.name()));
    }

    // 상시에서 날짜 기준으로 전환할 때 필요한 오프셋이 없으면 원래 기준을 유지한다.
    @ParameterizedTest
    @EnumSource(value = ReferenceType.class, names = {"COURSE_START", "COURSE_END", "MONTH_END"})
    void rejectsLeavingAlwaysWithoutRequiredOffsets(ReferenceType nextType) {
        ReflectionTestUtils.setField(template, "referenceType", ReferenceType.ALWAYS);
        ReflectionTestUtils.setField(template, "defaultOffsetDays", null);
        ReflectionTestUtils.setField(template, "requiresReview", false);
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(BusinessException.class,
                () -> service.update(user(UserRoleType.ADMIN), "11", request("""
                        {"version":0,"referenceType":"%s"}
                        """.formatted(nextType)))).getErrorCode());
        assertEquals(ReferenceType.ALWAYS, template.getReferenceType());
        assertEquals(1, template.getRevision());
        verify(templates, never()).flush();
        verifyNoInteractions(recalculation, audits);
    }

    // 없는 대상은 NOT_FOUND로 반환하고 다른 과정은 잠그지 않음
    @Test
    void rejectsMissingTemplate() {
        assertEquals(ErrorCode.NOT_FOUND, assertThrows(BusinessException.class,
                () -> service.update(user(UserRoleType.ADMIN), "99", request("{\"version\":0,\"title\":\"변경\"}")))
                .getErrorCode());
        verifyNoInteractions(courses, recalculation, audits);
    }

    // 비활성 영역을 새로 선택한 요청은 원래 영역과 개정을 유지
    @Test
    void rejectsInactiveDestinationArea() {
        var inactive = new Area("OFF", "비활성", 0, false, false);
        when(areas.findById(2L)).thenReturn(Optional.of(inactive));
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(BusinessException.class,
                () -> service.update(user(UserRoleType.ADMIN), "11", request("{\"version\":0,\"areaId\":\"2\"}")))
                .getErrorCode());
        assertEquals(1L, template.getArea().getId());
        assertEquals(1, template.getRevision());
        verifyNoInteractions(recalculation, audits);
    }

    // 재계산 실패를 삼키지 않고 전체 트랜잭션 실패로 전파하며 성공 감사는 남기지 않음
    @Test
    void propagatesRecalculationFailureWithoutAudit() {
        var course = mock(Course.class);
        when(course.getId()).thenReturn(7L);
        when(courses.findAllLockedByBusinessId(1L)).thenReturn(List.of(course));
        when(recalculation.recalculateTemplate(7L, template)).thenThrow(new IllegalStateException("계산 실패"));
        assertThrows(IllegalStateException.class,
                () -> service.update(user(UserRoleType.ADMIN), "11", request("{\"version\":0,\"title\":\"변경\"}")));
        verifyNoInteractions(audits);
    }

    // 새 문서 연결은 공개 범위·중복·ID 범위를 검증하고 실패 시 기존 연결과 감사 상태를 보존한다.
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"visible", "unavailable", "duplicate", "overflow"})
    void validatesNewDocumentLinksBeforeChangingTemplate(String mode) {
        String ids = switch (mode) {
            case "duplicate" -> "[\"2\",\"2\"]";
            case "overflow" -> "[\"9223372036854775808\"]";
            default -> "[\"3\",\"2\"]";
        };
        if (mode.equals("visible")) {
            when(documents.visibleTitles(1L, List.of(2L, 3L), true))
                    .thenReturn(java.util.Map.of(2L, "문서 2", 3L, "문서 3"));
            var updated = service.update(user(UserRoleType.ADMIN), "11",
                    request("{\"version\":0,\"documentIds\":" + ids + "}"));
            assertEquals(List.of("2", "3"), updated.template().documentIds());
            assertEquals(2, updated.template().revision());
            assertEquals(1, updated.template().version());
        } else {
            var error = assertThrows(BusinessException.class, () -> service.update(user(UserRoleType.ADMIN), "11",
                    request("{\"version\":0,\"documentIds\":" + ids + "}")));
            assertEquals(ErrorCode.VALIDATION_ERROR, error.getErrorCode());
            assertTrue(template.getDocumentIds().isEmpty());
            verifyNoInteractions(audits, recalculation);
        }
    }

    // 태그 연결의 순서 변경·생략은 기존 판을 유지하고 빈 배열은 실제 연결을 해제한다.
    @Test
    void updatesTagLinksAndSkipsOrderOnlyChanges() {
        var first = mock(TemplateTag.class);
        var second = mock(TemplateTag.class);
        when(first.getId()).thenReturn(2L);
        when(first.isActive()).thenReturn(true);
        when(second.getId()).thenReturn(3L);
        when(second.isActive()).thenReturn(true);
        when(tags.findForBusiness(1L, List.of(2L, 3L))).thenReturn(List.of(first, second));
        var added = service.update(user(UserRoleType.ADMIN), "11",
                request("{\"version\":0,\"tagIds\":[\"3\",\"2\"]}"));
        assertEquals(List.of("2", "3"), added.template().tagIds());
        assertEquals(1, added.template().version());
        assertEquals(2, added.template().revision());
        var reordered = service.update(user(UserRoleType.ADMIN), "11",
                request("{\"version\":1,\"tagIds\":[\"2\",\"3\"]}"));
        assertEquals(1, reordered.template().version());
        var omitted = service.update(user(UserRoleType.ADMIN), "11",
                request("{\"version\":1,\"title\":\"업무\"}"));
        assertEquals(List.of("2", "3"), omitted.template().tagIds());
        assertEquals(1, omitted.template().version());
        var cleared = service.update(user(UserRoleType.ADMIN), "11",
                request("{\"version\":1,\"tagIds\":[]}"));
        assertTrue(cleared.template().tagIds().isEmpty());
        assertEquals(2, cleared.template().version());
        assertEquals(3, cleared.template().revision());
        verify(audits, times(2)).saveAndFlush(any());
    }

    // 비활성 태그는 새 연결을 막되 기존 연결을 생략하거나 유지하는 저장은 허용한다.
    @Test
    void retainsExistingInactiveTagButRejectsNewLink() {
        var tag = mock(TemplateTag.class);
        when(tag.getId()).thenReturn(2L);
        when(tag.isActive()).thenReturn(false);
        when(tags.findForBusiness(1L, List.of(2L))).thenReturn(List.of(tag));
        assertEquals(ErrorCode.VALIDATION_ERROR, assertThrows(BusinessException.class,
                () -> service.update(user(UserRoleType.ADMIN), "11", request("{\"version\":0,\"tagIds\":[\"2\"]}")))
                .getErrorCode());
        assertTrue(template.getTags().isEmpty());
        template.getTags().add(tag);
        var unchanged = service.update(user(UserRoleType.ADMIN), "11", request("{\"version\":0,\"title\":\"업무\"}"));
        assertEquals(List.of("2"), unchanged.template().tagIds());
        assertEquals(0, unchanged.template().version());
        verifyNoInteractions(audits, recalculation);
    }

    // 다른 사업·없는 태그·중복·Long 상한 초과를 거부하고 기존 설정과 감사를 보존한다.
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "[\"99\"]", "[\"2\",\"2\"]", "[\"9223372036854775808\"]"
    })
    void rejectsUnavailableOrInvalidTagLinks(String ids) {
        var error = assertThrows(BusinessException.class, () -> service.update(user(UserRoleType.ADMIN), "11",
                request("{\"version\":0,\"tagIds\":" + ids + "}")));
        assertEquals(ErrorCode.VALIDATION_ERROR, error.getErrorCode());
        assertTrue(template.getTags().isEmpty());
        assertEquals(0, template.getVersion());
        verifyNoInteractions(audits, recalculation);
    }

    // JSON에서 실제 요청 DTO를 구성
    private UpdateTemplateRequest request(String json) {
        return mapper.readValue(json, UpdateTemplateRequest.class);
    }

    // 현재 인증 역할만 바꿔 권한 경계를 비교
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo("3", "admin@example.com", "관리자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null, null, null)));
    }
}
