package com.team1.portal.domain.integration.service;

import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.home.service.HomeDeadlines;
import com.team1.portal.domain.integration.dto.CourseSummaryResponse;
import com.team1.portal.domain.integration.repository.ApiClientRepository;
import com.team1.portal.domain.integration.repository.CourseSummaryRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@Service
public class CourseSummaryService {
    private final CourseSummaryRepository summaries;
    private final ApiClientRepository clients;
    private final HolidayRepository holidays;
    private final Clock clock;
    private final int dueSoonBusinessDays;

    // 홈과 같은 영업일 기준으로 외부 요약의 임박 업무를 계산한다.
    public CourseSummaryService(
            CourseSummaryRepository summaries,
            ApiClientRepository clients,
            HolidayRepository holidays,
            Clock clock,
            @Value("${portal.home.due-soon-business-days:2}") int dueSoonBusinessDays
    ) {
        this.summaries = summaries;
        this.clients = clients;
        this.holidays = holidays;
        this.clock = clock;
        this.dueSoonBusinessDays = dueSoonBusinessDays;
    }

    // 토큰에 허용되지 않은 단건은 존재하지 않는 과정과 같은 응답을 반환한다.
    @Transactional(readOnly = true)
    public CourseSummaryResponse get(long clientId, String externalKey) {
        LocalDate today = today();
        return summaries.find(clientId, externalKey, today, dueSoonEnd(today))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }

    // 사업 접근을 확인하고 동일한 DB 스냅샷에서 결과와 전체 건수를 읽는다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CourseSummaryResponse.Page list(
            long clientId, // 인증된 발급 ID
            Long businessId, // 요청한 사업 ID
            LocalDate from, // 시작일 하한, 없으면 null
            int page, // 0부터 시작하는 페이지
            int size // 요청한 페이지 크기
    ) {
        if (businessId == null || businessId < 1 || page < 0 || size < 1 || size > 100) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
        if (!clients.allowsBusiness(clientId, businessId)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        LocalDate today = today();
        long total = summaries.count(businessId, from);
        long offset = (long) page * size;
        List<CourseSummaryResponse> items = offset >= total ? List.of()
                : summaries.findPage(businessId, from, size, offset, today, dueSoonEnd(today));
        return new CourseSummaryResponse.Page(items, page, size, total, Math.ceilDiv(total, size));
    }

    // 서버 기본 시간대와 무관하게 한국 날짜를 사용한다.
    private LocalDate today() {
        return LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
    }

    // 주말과 등록 휴일을 제외한 임박 마지막 날짜를 계산한다.
    private LocalDate dueSoonEnd(LocalDate today) {
        return HomeDeadlines.dueSoonEnd(today, dueSoonBusinessDays, holidays.findHolidayDates());
    }
}
