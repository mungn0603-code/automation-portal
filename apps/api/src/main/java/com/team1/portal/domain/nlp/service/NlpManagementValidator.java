package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class NlpManagementValidator {
    private final BusinessRepository businesses;

    // 공개 사업을 정렬하고 새 연결만 활성 상태를 검사해 기존 연결의 저장을 허용한다.
    public List<Long> validateBusinesses(
            String scope, // ALL 또는 SELECTED 공개 범위
            List<String> requested, // 요청한 사업 ID
            List<Long> existing // 유지할 수 있는 기존 사업 ID, 등록은 빈 목록
    ) {
        var ids = requested.stream().map(value -> parseId(value, "businessIds")).sorted().toList();
        var addedIds = ids.stream().filter(id -> !existing.contains(id)).toList();
        if (ids.stream().distinct().count() != ids.size()
                || ("ALL".equals(scope) && !ids.isEmpty())
                || ("SELECTED".equals(scope) && ids.isEmpty())
                || (!addedIds.isEmpty() && businesses.countByIdInAndActiveTrue(addedIds) != addedIds.size())) {
            throw invalid("businessIds", "공개 범위에 맞는 중복 없는 활성 사업을 지정해 주세요.");
        }
        return ids;
    }

    // 파일에 연결된 비활성 사업도 대상 환경에 등록돼 있다면 공개 범위 참조를 복원한다.
    public List<Long> validateImportedBusinesses(String scope, List<String> requested) {
        var ids = requested.stream().map(value -> parseId(value, "businessIds")).sorted().toList();
        if (ids.stream().distinct().count() != ids.size()
                || ("ALL".equals(scope) != ids.isEmpty())
                || (!ids.isEmpty() && businesses.findAllById(ids).size() != ids.size())) {
            throw invalid("businessIds", "공개 범위에 맞는 중복 없는 사업을 지정해 주세요.");
        }
        return ids;
    }

    // 관리 ID의 양의 정수 형식과 Long 범위를 검사하고 입력 원문은 오류에 포함하지 않는다.
    public static long parseId(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid(field, "올바른 ID를 입력해 주세요.");
        }
    }

    // 여러 필드의 연결 조건 오류를 동일한 기본 문구로 구성한다.
    public static BusinessException invalid(String field) {
        return invalid(field, "입력 값과 연결 조건을 확인해 주세요.");
    }

    // 검증 목적에 맞는 문구와 필드 이름으로 공통 입력 오류를 구성한다.
    public static BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}
