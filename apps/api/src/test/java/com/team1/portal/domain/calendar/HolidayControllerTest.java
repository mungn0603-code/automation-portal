package com.team1.portal.domain.calendar;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.auth.interceptor.AuthenticationInterceptor;
import com.team1.portal.domain.calendar.controller.HolidayController;
import com.team1.portal.domain.calendar.dto.HolidayResponse;
import com.team1.portal.domain.calendar.entity.Holiday;
import com.team1.portal.domain.calendar.entity.HolidaySource;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.calendar.service.HolidayDeadlineService;
import com.team1.portal.domain.calendar.service.HolidayManagementService;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.GlobalExceptionHandler;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class HolidayControllerTest {
    private static final String CREATE_BODY = """
            {"date":"2026-11-20","name":"  회사 휴무  "}
            """;

    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final HolidayDeadlineService deadlines = mock(HolidayDeadlineService.class);
    private final HolidayManagementService service = new HolidayManagementService(
            holidays, new TaskReadPolicy(), audits, users, JsonMapper.builder().build(), Clock.systemUTC(), deadlines
    );
    private final MockMvc mvc =
            MockMvcBuilders.standaloneSetup(new HolidayController(service))
                    .setControllerAdvice(new GlobalExceptionHandler()).build();

    // 활성 담당자의 기간 조회에는 같은 날의 두 출처를 모두 반환한다.
    @Test
    void listsBothHolidaySourcesForActiveUser() throws Exception {
        var date = LocalDate.of(2026, 11, 20);
        var pageable = PageRequest.of(0, 20, Sort.by("holidayDate", "source", "id"));
        when(holidays.findAllByHolidayDateBetween(date, date, pageable)).thenReturn(new PageImpl<>(
                List.of(holiday(date, 1L, HolidaySource.API), holiday(date, 2L, HolidaySource.MANUAL)), pageable, 2
        ));
        mvc.perform(get("/api/holidays").param("from", date.toString()).param("to", date.toString())
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, user(UserRoleType.ASSIGNEE)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.items[0].source").value("API"))
                .andExpect(jsonPath("$.items[1].source").value("MANUAL"));
    }

    // 관리자가 등록하면 입력 이름을 정리하고 수동 출처와 초기 버전을 반환한다.
    @Test
    void createsManualHolidayForAdmin() throws Exception {
        when(deadlines.apply(any())).thenReturn(new HolidayResponse.Recalculation(2, 1));
        when(users.getReferenceById(1L)).thenReturn(new User("admin@example.test", "관리자", UserStatus.ACTIVE, null));
        when(holidays.saveAndFlush(any(Holiday.class))).thenAnswer(invocation -> {
            Holiday holiday = invocation.getArgument(0);
            ReflectionTestUtils.setField(holiday, "id", 11L);
            return holiday;
        });
        mvc.perform(post("/api/admin/holidays").contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY)
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, user(UserRoleType.ADMIN)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.holiday.name").value("회사 휴무"))
                .andExpect(jsonPath("$.holiday.source").value("MANUAL"))
                .andExpect(jsonPath("$.holiday.version").value(0))
                .andExpect(jsonPath("$.recalculation.deadlineChangedTaskCount").value(1));
    }

    // 날짜와 출처의 고유 제약 위반은 중복 등록 충돌로 처리한다.
    @Test
    void rejectsDuplicateManualHoliday() throws Exception {
        when(holidays.saveAndFlush(any(Holiday.class))).thenThrow(new DataIntegrityViolationException(
                "duplicate", new ConstraintViolationException(
                        "duplicate", new SQLException("duplicate", "23505"), "holidays_holiday_date_source_key"
                )
        ));
        mvc.perform(post("/api/admin/holidays").contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY)
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, user(UserRoleType.ADMIN)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
        verifyNoInteractions(audits);
    }

    // 실제 관리자 역할이 없는 활성 계정은 회사 휴무를 등록할 수 없다.
    @Test
    void deniesCreationToAssignee() throws Exception {
        mvc.perform(post("/api/admin/holidays").contentType(MediaType.APPLICATION_JSON).content(CREATE_BODY)
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, user(UserRoleType.ASSIGNEE)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ACCESS_DENIED"));
        verifyNoInteractions(holidays, audits);
    }

    // 이름만 수정하면 날짜가 유지되고 정규화한 이름과 새 버전을 반환한다.
    @Test
    void updatesManualHolidayNameWithCurrentVersion() throws Exception {
        var holiday = holiday(LocalDate.of(2026, 11, 20), 11L, HolidaySource.MANUAL);
        when(holidays.findLockedById(11L)).thenReturn(Optional.of(holiday));
        when(users.getReferenceById(1L)).thenReturn(new User("admin@example.test", "관리자", UserStatus.ACTIVE, null));
        when(holidays.saveAndFlush(holiday)).thenAnswer(invocation -> {
            ReflectionTestUtils.setField(holiday, "version", 1L);
            return holiday;
        });

        mvc.perform(patch("/api/admin/holidays/11").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"name":"  변경한 휴무  "}
                                """)
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, user(UserRoleType.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.holiday.date").value("2026-11-20"))
                .andExpect(jsonPath("$.holiday.name").value("변경한 휴무"))
                .andExpect(jsonPath("$.holiday.version").value(1));
    }

    // 공공데이터 행과 오래된 버전의 수동 행은 수정·삭제할 수 없다.
    @ParameterizedTest
    @CsvSource({"API,0", "MANUAL,1"})
    void rejectsManualChangesForWrongSourceOrVersion(HolidaySource source, long requestedVersion) throws Exception {
        var holiday = holiday(LocalDate.of(2026, 11, 20), 11L, source);
        when(holidays.findLockedById(11L)).thenReturn(Optional.of(holiday));
        var admin = user(UserRoleType.ADMIN);

        mvc.perform(patch("/api/admin/holidays/11").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":%d,"name":"변경한 휴무"}
                                """.formatted(requestedVersion))
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, admin))
                .andExpect(status().isConflict());
        mvc.perform(delete("/api/admin/holidays/11").param("version", Long.toString(requestedVersion))
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, admin))
                .andExpect(status().isConflict());
        verify(holidays, never()).saveAndFlush(any(Holiday.class));
        verify(holidays, never()).delete(any(Holiday.class));
        verifyNoInteractions(audits);
    }

    // 현재 버전으로 수동 휴무를 삭제하면 대상 ID를 반환한다.
    @Test
    void deletesManualHolidayWithCurrentVersion() throws Exception {
        var holiday = holiday(LocalDate.of(2026, 11, 20), 11L, HolidaySource.MANUAL);
        when(holidays.findLockedById(11L)).thenReturn(Optional.of(holiday));
        when(users.getReferenceById(1L)).thenReturn(new User("admin@example.test", "관리자", UserStatus.ACTIVE, null));

        mvc.perform(delete("/api/admin/holidays/11").param("version", "0")
                        .requestAttr(AuthenticationInterceptor.CURRENT_USER, user(UserRoleType.ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("11"));
        verify(holidays).delete(holiday);
    }

    // 목록의 두 출처를 구분하기 위한 저장 행을 만든다.
    private Holiday holiday(LocalDate date, long id, HolidaySource source) {
        var holiday = new Holiday(date, "휴일");
        ReflectionTestUtils.setField(holiday, "id", id);
        ReflectionTestUtils.setField(holiday, "source", source);
        return holiday;
    }

    // 테스트 요청에 사용할 활성 계정을 만든다.
    private AuthResponse.UserInfo user(UserRoleType role) {
        return new AuthResponse.UserInfo(
                "1", "user@example.test", "사용자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(role, null, null, null, null))
        );
    }
}
