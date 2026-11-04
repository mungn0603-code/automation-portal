package com.team1.portal.global.seed;

import com.team1.portal.PortalApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;


public final class DevelopmentSeedCommand {
    // 별도 main으로만 실행하는 개발용 통합 시드 진입점
    private DevelopmentSeedCommand() {
    }

    // 사업 CSV를 검증하고 전체 개발 데이터를 입력한 뒤 종료
    public static void main(String[] args) {
        if (args.length != 0) {
            throw new IllegalArgumentException("인자 없이 developmentSeed 명령을 실행해 주세요.");
        }
        var rows = BusinessSeedCsv.readDefault();
        LoginSeedCsv.validate();
        try (var context = new SpringApplicationBuilder(PortalApplication.class)
                .profiles("development-seed")
                .web(WebApplicationType.NONE)
                .run()) {
            var result = context.getBean(DevelopmentSeedService.class).apply(rows);
            System.out.printf(
                    "개발 데이터 입력: 사업 %d, 조직 %d, 영역 %d, 사용자 %d개 신규 생성 (기존 사업 %d개 유지)%n",
                    result.businesses().createdIds().size(),
                    result.login().orgUnitIds().size(),
                    result.login().areaIds().size(),
                    result.login().userIds().size(),
                    result.businesses().skippedCount()
            );
        }
    }
}
