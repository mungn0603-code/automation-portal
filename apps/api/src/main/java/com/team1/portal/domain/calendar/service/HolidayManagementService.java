package com.team1.portal.domain.calendar.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.calendar.dto.CreateHolidayRequest;
import com.team1.portal.domain.calendar.dto.HolidayQuery;
import com.team1.portal.domain.calendar.dto.HolidayResponse;
import com.team1.portal.domain.calendar.dto.UpdateHolidayRequest;
import com.team1.portal.domain.calendar.entity.Holiday;
import com.team1.portal.domain.calendar.entity.HolidaySource;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse.FieldError;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.List;

@Service
@RequiredArgsConstructor
public class HolidayManagementService {
    private final HolidayRepository holidays;
    private final TaskReadPolicy policy;
    private final AuditLogRepository audits;
    private final UserRepository users;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final HolidayDeadlineService deadlines;

    // 활성 사용자가 지정 기간의 두 출처 휴일을 조회한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public HolidayResponse.Page list(UserInfo user, HolidayQuery query) {
        policy.requireActive(user);
        if (query.from().isAfter(query.to()) || (long) query.page() * query.size() > Integer.MAX_VALUE) {
            String field = query.from().isAfter(query.to()) ? "to" : "page";
            throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                    List.of(new FieldError(field, "조회 기간과 페이지 범위를 확인해 주세요.")));
        }
        var pageable = PageRequest.of(query.page(), query.size(), Sort.by("holidayDate", "source", "id"));
        var results = holidays.findAllByHolidayDateBetween(query.from(), query.to(), pageable);
        return new HolidayResponse.Page(
                results.map(HolidayResponse::from).getContent(), query.page(), query.size(),
                results.getTotalElements(), results.getTotalPages()
        );
    }

    // 관리자 회사 휴무 등록과 감사 기록을 함께 저장한다.
    @Transactional
    public HolidayResponse.Saved create(UserInfo user, CreateHolidayRequest request) {
        requireAdmin(user);
        var beforeDates = deadlines.beginChange();
        var holiday = save(new Holiday(request.date(), request.name()));
        var result = HolidayResponse.from(holiday);
        audit(user, "HOLIDAY_CREATE", holiday.getId(), null, result);
        return new HolidayResponse.Saved(result, deadlines.apply(beforeDates));
    }

    // 수동 휴무의 목록 버전을 확인하고 변경된 날짜 또는 이름을 저장한다.
    @Transactional
    public HolidayResponse.Saved update(UserInfo user, long id, UpdateHolidayRequest request) {
        requireAdmin(user);
        if (request.date() == null && request.name() == null) {
            throw invalid("date", "변경할 날짜 또는 이름을 지정해 주세요.");
        }

        var beforeDates = deadlines.beginChange();
        var holiday = manualHolidayForChange(id, request.version());
        var before = HolidayResponse.from(holiday);
        var date = request.date() == null ? holiday.getHolidayDate() : request.date();
        String name = request.name() == null ? holiday.getName() : request.name();
        if (!holiday.change(date, name)) {
            return new HolidayResponse.Saved(before, HolidayResponse.Recalculation.NONE);
        }

        var after = HolidayResponse.from(save(holiday));
        audit(user, "HOLIDAY_UPDATE", id, before, after);
        return new HolidayResponse.Saved(after, deadlines.apply(beforeDates));
    }

    // 현재 버전과 일치하는 수동 휴무만 지우고 감사에는 삭제 전 상태를 남긴다.
    @Transactional
    public HolidayResponse.Deleted delete(UserInfo user, long id, Long version) {
        requireAdmin(user);
        var beforeDates = deadlines.beginChange();
        var holiday = manualHolidayForChange(id, version);
        var before = HolidayResponse.from(holiday);
        holidays.delete(holiday);
        holidays.flush();
        audit(user, "HOLIDAY_DELETE", id, before, null);
        return new HolidayResponse.Deleted(before.id(), deadlines.apply(beforeDates));
    }

    // 변경 대상의 존재·출처·버전을 잠근 상태에서 확인한다.
    private Holiday manualHolidayForChange(long id, Long version) {
        if (id < 1) {
            throw invalid("holidayId", "양의 휴일 ID를 입력해 주세요.");
        }
        if (version == null || version < 0) {
            throw invalid("version", "조회한 0 이상의 버전을 입력해 주세요.");
        }
        var holiday = holidays.findLockedById(id).orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (holiday.getSource() != HolidaySource.MANUAL || holiday.getVersion() != version) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return holiday;
    }

    // 등록과 수정에서 같은 날짜의 수동 휴무가 겹치면 동일한 오류를 반환한다.
    private Holiday save(Holiday holiday) {
        try {
            return holidays.saveAndFlush(holiday);
        } catch (DataIntegrityViolationException exception) {
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && "holidays_holiday_date_source_key".equals(violation.getConstraintName())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
    }

    // 목록 열람과 수동 휴무 변경의 권한을 구분한다.
    private void requireAdmin(UserInfo user) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 실제 요청자와 수동 휴무 전후 값을 변경 트랜잭션에 기록한다.
    private void audit(UserInfo user, String action, long id, HolidayResponse before, HolidayResponse after) {
        audits.save(new AuditLog(
                users.getReferenceById(Long.valueOf(user.id())), action, "HOLIDAY", id,
                before == null ? null : mapper.writeValueAsString(before),
                after == null ? null : mapper.writeValueAsString(after),
                clock.instant()
        ));
    }

    // 입력 오류에 해당 필드와 이유를 함께 표현한다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(new FieldError(field, message)));
    }
}
