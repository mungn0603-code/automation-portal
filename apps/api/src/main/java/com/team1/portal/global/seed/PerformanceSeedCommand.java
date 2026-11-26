package com.team1.portal.global.seed;

import com.team1.portal.PortalApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

public final class PerformanceSeedCommand {
    // 성능 검증 전용 Gradle 명령으로 실행한다.
    private PerformanceSeedCommand() {
    }

    // 서버와 정기 작업을 실행하지 않고 성능 데이터만 입력한다.
    public static void main(String[] args) {
        if (args.length != 0) {
            throw new IllegalArgumentException("인자 없이 performanceSeed 명령을 실행해 주세요.");
        }
        try (var context = new SpringApplicationBuilder(PortalApplication.class)
                .profiles("development-seed")
                .web(WebApplicationType.NONE)
                .run()) {
            var result = context.getBean(PerformanceSeedService.class).apply();
            System.out.printf("성능 시드 사업 ID=%d, 과정 %d개, 업무 %d개 (%s)%n",
                    result.businessId(), result.courses(), result.tasks(), result.created() ? "생성" : "기존 데이터");
        }
    }
}
