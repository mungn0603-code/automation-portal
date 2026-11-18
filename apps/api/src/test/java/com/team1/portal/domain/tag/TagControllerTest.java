package com.team1.portal.domain.tag;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.auth.session.AuthSession;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.tag.controller.TagController;
import com.team1.portal.domain.tag.dto.TagResponse;
import com.team1.portal.domain.tag.repository.TagRepository;
import com.team1.portal.domain.tag.service.TagService;
import com.team1.portal.domain.tag.service.TagChangeService;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TagControllerTest {
    private final TagRepository tags = mock(TagRepository.class);
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final AuthSession session = mock(AuthSession.class);
    private MockMvc mvc;

    // 실제 HTTP 검증·세션·서비스를 연결하고 저장소만 대체한다.
    @BeforeEach
    void setUp() {
        var service = new TagService(tags, businesses, users, audits, new ObjectMapper(),
                Clock.fixed(Instant.EPOCH, ZoneOffset.UTC));
        mvc = MockMvcBuilders.standaloneSetup(new TagController(service, mock(TagChangeService.class)))
                .addInterceptors(new AuthenticationInterceptor(session, List.of("http://localhost:5173")))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(UserRoleType.ADMIN)));
        when(businesses.findById(1L)).thenReturn(Optional.of(new Business("사업", 0, true)));
        when(users.getReferenceById(1L)).thenReturn(mock(User.class));
    }

    // 공백을 정리한 이름으로 등록하고 실제 관리자·대상·시각을 감사에 남긴다.
    @Test
    void createsTrimmedTagAndRecordsAudit() throws Exception {
        when(tags.create(1L, "정산")).thenReturn(Optional.of(new TagResponse.TagInfo("7", "1", "정산", true, 0)));
        mvc.perform(post("/api/admin/tags").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"businessId\":\"1\",\"name\":\"  정산  \"}"))
                .andExpect(status().isCreated()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.tag.id").value("7"))
                .andExpect(jsonPath("$.tag.businessId").value("1"))
                .andExpect(jsonPath("$.tag.name").value("정산"));
        var audit = ArgumentCaptor.forClass(AuditLog.class);
        verify(audits).save(audit.capture());
        assertEquals("CREATE", audit.getValue().getAction());
        assertEquals("TAG", audit.getValue().getTargetType());
        assertEquals(7L, audit.getValue().getTargetId());
        assertEquals(Instant.EPOCH, audit.getValue().getCreatedAt());
        assertNull(audit.getValue().getBeforeData());
        assertEquals("정산", new ObjectMapper().readTree(audit.getValue().getAfterData()).get("name").asString());
    }

    // 같은 사업 이름의 등록 경합은 409로 반환하고 성공 감사는 남기지 않는다.
    @Test
    void rejectsDuplicateWithoutAudit() throws Exception {
        when(tags.create(1L, "정산")).thenReturn(Optional.empty());
        mvc.perform(post("/api/admin/tags").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"businessId\":\"1\",\"name\":\"정산\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CONFLICT"));
        verifyNoInteractions(audits, users);
    }

    // 이름 길이 경계는 앞뒤 공백을 제거한 뒤 검사한다.
    @ParameterizedTest
    @CsvSource({"0,400", "1,201", "50,201", "51,400"})
    void validatesTrimmedNameLength(int length, int expected) throws Exception {
        String name = "가".repeat(length);
        when(tags.create(1L, name)).thenReturn(Optional.of(new TagResponse.TagInfo("7", "1", name, true, 0)));
        mvc.perform(post("/api/admin/tags").header("Origin", "http://localhost:5173")
                        .contentType("application/json")
                        .content("{\"businessId\":\"1\",\"name\":\" " + name + " \"}"))
                .andExpect(status().is(expected));
        if (expected == 400) {
            verifyNoInteractions(tags, audits);
        }
    }

    // 빈 목록·마지막 페이지에서도 사업별 개수와 페이지 정보를 보존한다.
    @ParameterizedTest
    @CsvSource({"0,0,0", "1,3,2", "2,3,2"})
    void listsTagsWithPageMetadata(int page, long total, long totalPages) throws Exception {
        var items = page == 1 ? List.of(new TagResponse.TagInfo("7", "1", "정산", true, 0)) : List.<TagResponse.TagInfo>of();
        when(tags.count(1L, "active")).thenReturn(total);
        when(tags.list(1L, 2, page * 2, "active")).thenReturn(items);
        mvc.perform(get("/api/admin/tags").param("businessId", "1").param("page", Integer.toString(page))
                        .param("size", "2"))
                .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.items.length()").value(items.size()))
                .andExpect(jsonPath("$.page").value(page))
                .andExpect(jsonPath("$.totalElements").value(total))
                .andExpect(jsonPath("$.totalPages").value(totalPages));
        verifyNoInteractions(audits);
    }

    // 관리자 화면 열람 전용을 포함한 다른 역할은 등록·조회 모두 저장소 접근 전에 거부한다.
    @ParameterizedTest
    @EnumSource(value = UserRoleType.class, names = {"ASSIGNEE", "LEADER", "VIEWER"})
    void rejectsNonAdminForBothEndpoints(UserRoleType role) throws Exception {
        when(session.currentUser(any())).thenReturn(new AuthResponse(user(role)));
        mvc.perform(get("/api/admin/tags").param("businessId", "1"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        mvc.perform(post("/api/admin/tags").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"businessId\":\"1\",\"name\":\"정산\"}"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(tags, businesses, audits);
    }

    // 누락·잘못된 형식·Long 상한을 넘는 사업 ID를 공통 입력 오류로 반환한다.
    @ParameterizedTest
    @ValueSource(strings = {"", "0", "-1", "abc", "9223372036854775808"})
    void rejectsInvalidBusinessId(String businessId) throws Exception {
        mvc.perform(get("/api/admin/tags").param("businessId", businessId))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.fieldErrors[0].field").value("businessId"));
        verifyNoInteractions(tags, audits);
    }

    // 없는 사업과 비활성 사업은 등록·목록 조회의 필드 오류로 반환한다.
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsUnavailableBusiness(boolean missing) throws Exception {
        when(businesses.findById(1L)).thenReturn(missing ? Optional.empty()
                : Optional.of(new Business("비활성", 0, false)));
        mvc.perform(get("/api/admin/tags").param("businessId", "1"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/admin/tags").header("Origin", "http://localhost:5173")
                        .contentType("application/json").content("{\"businessId\":\"1\",\"name\":\"정산\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(tags, audits);
    }

    // 페이지 음수·범위 초과·오프셋 오버플로는 조회 전에 차단한다.
    @ParameterizedTest
    @CsvSource({"-1,20", "0,0", "0,101", "2147483647,100"})
    void rejectsInvalidPage(int page, int size) throws Exception {
        mvc.perform(get("/api/admin/tags").param("businessId", "1").param("page", Integer.toString(page))
                        .param("size", Integer.toString(size)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(tags, audits);
    }

    // 태그 변경 요청도 공통 Origin 검사를 우회할 수 없다.
    @Test
    void rejectsUntrustedOriginBeforeService() throws Exception {
        mvc.perform(post("/api/admin/tags").header("Origin", "https://example.com")
                        .contentType("application/json").content("{\"businessId\":\"1\",\"name\":\"정산\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ORIGIN_NOT_ALLOWED"));
        verifyNoInteractions(tags, businesses, audits);
    }

    // 역할만 바꾸어 같은 활성 사용자의 권한을 비교한다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo("1", "tag-test@example.com", "시험 사용자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(role, RoleScopeType.ALL, null,
                role == UserRoleType.VIEWER ? ViewerTargetRole.ADMIN : null, null)));
    }
}
