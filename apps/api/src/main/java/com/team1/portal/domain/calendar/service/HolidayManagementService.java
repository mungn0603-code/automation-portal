package com.team1.portal.domain.calendar.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.calendar.dto.CreateHolidayRequest;
import com.team1.portal.domain.calendar.dto.HolidayQuery;
import com.team1.portal.domain.calendar.dto.HolidayResponse;
import com.team1.portal.domain.calendar.entity.Holiday;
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
    public HolidayResponse.Created create(UserInfo user, CreateHolidayRequest request) {
        policy.requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        Holiday stored;
        try {
            stored = holidays.saveAndFlush(new Holiday(request.date(), request.name()));
        } catch (DataIntegrityViolationException exception) {
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && "holidays_holiday_date_source_key".equals(violation.getConstraintName())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
        var result = HolidayResponse.from(stored);
        audits.save(new AuditLog(
                users.getReferenceById(Long.valueOf(user.id())), "HOLIDAY_CREATE", "HOLIDAY", stored.getId(),
                null, mapper.writeValueAsString(result), clock.instant()
        ));
        return new HolidayResponse.Created(result);
    }
}
