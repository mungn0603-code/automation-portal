package com.team1.portal.domain.tag.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.tag.dto.CreateTagRequest;
import com.team1.portal.domain.tag.dto.TagQuery;
import com.team1.portal.domain.tag.dto.TagResponse;
import com.team1.portal.domain.tag.repository.TagRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TagService {
    private final TagRepository tags;
    private final BusinessRepository businesses;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 활성 사업의 태그와 실제 처리자 감사 기록을 한 트랜잭션에 저장한다.
    @Transactional
    public TagResponse create(AuthResponse.UserInfo user, CreateTagRequest request) {
        requireAdmin(user);
        long businessId = activeBusiness(request.businessId());
        var tag = tags.create(businessId, request.name())
                .orElseThrow(() -> new BusinessException(ErrorCode.CONFLICT));
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "CREATE", "TAG", Long.parseLong(tag.id()),
                null, mapper.writeValueAsString(tag), clock.instant()
        ));
        return new TagResponse(tag);
    }

    // 전체 개수와 현재 페이지를 같은 DB 스냅샷에서 조회한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TagResponse.Page list(AuthResponse.UserInfo user, TagQuery query) {
        requireAdmin(user);
        long businessId = activeBusiness(query.businessId());
        long offset = (long) query.page() * query.size();
        if (offset > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 초과했습니다.");
        }
        long total = tags.count(businessId, query.state());
        return new TagResponse.Page(
                tags.list(businessId, query.size(), (int) offset, query.state()), query.page(), query.size(),
                total, (total + query.size() - 1) / query.size()
        );
    }

    // ID의 Long 범위와 현재 사업 활성 상태를 확인한다.
    private long activeBusiness(String value) {
        long id;
        try {
            id = Long.parseLong(value);
            if (id <= 0) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException exception) {
            throw invalid("businessId", "활성 사업 ID를 지정해 주세요.");
        }
        if (businesses.findById(id).filter(business -> business.isActive()).isEmpty()) {
            throw invalid("businessId", "활성 사업을 선택해 주세요.");
        }
        return id;
    }

    // 관리자 화면 열람 권한과 구분해 실제 활성 관리자만 관리 API를 허용한다.
    private void requireAdmin(AuthResponse.UserInfo user) {
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 입력 필드를 유지한 공통 검증 오류를 구성한다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}
