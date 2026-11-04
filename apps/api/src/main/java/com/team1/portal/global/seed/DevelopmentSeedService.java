package com.team1.portal.global.seed;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@Profile("development-seed")
@RequiredArgsConstructor
public class DevelopmentSeedService {
    private final BusinessSeedService businessSeedService;
    private final LoginSeedService loginSeedService;

    // 사업 → 조직·영역·사용자·역할 순서로 입력하며 하나라도 실패하면 전체 롤백
    @Transactional
    public Result apply(List<BusinessSeedCsv.Row> rows) {
        LoginSeedCsv.validate();
        var businesses = businessSeedService.apply(rows);
        var login = loginSeedService.apply();
        return new Result(businesses, login);
    }

    public record Result(
            BusinessSeedService.Result businesses, // 사업 신규 생성·기존 유지 결과
            LoginSeedService.SeedResult login // 조직·영역·사용자 신규 생성 결과
    ) {
    }
}
