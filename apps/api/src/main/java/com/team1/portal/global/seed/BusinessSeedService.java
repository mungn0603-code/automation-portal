package com.team1.portal.global.seed;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Service
@Profile("development-seed")
@RequiredArgsConstructor
public class BusinessSeedService {
    private final BusinessRepository businesses;

    // 검증된 사업 목록 중 없는 이름만 한 트랜잭션으로 저장
    @Transactional
    public Result apply(List<BusinessSeedCsv.Row> rows) {
        List<Long> createdIds = new ArrayList<>();
        int skippedCount = 0;
        for (var row : rows) {
            if (businesses.findByName(row.name()).isPresent()) {
                skippedCount++;
                continue;
            }
            var business = businesses.save(
                    new Business(row.name(), row.sortOrder(), row.active())
            );
            createdIds.add(business.getId());
        }
        businesses.flush();
        return new Result(createdIds, skippedCount);
    }

    public record Result(
            List<Long> createdIds, // 이번 실행에서 새로 생성한 사업 ID
            int skippedCount // 기존 이름이 있어 변경 없이 건너뛴 수
    ) {
        // 결과 목록을 복사해 외부에서 변경하지 못하도록 보존
        public Result {
            createdIds = List.copyOf(createdIds);
        }
    }
}
