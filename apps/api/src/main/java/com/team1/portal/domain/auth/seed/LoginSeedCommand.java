package com.team1.portal.domain.auth.seed;

import com.team1.portal.PortalApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

// 로그인 테스트 데이터만 입력하고 종료. 일반 서버 실행에서는 호출하지 않음
public final class LoginSeedCommand {
    private LoginSeedCommand() {
    }

    public static void main(String[] args) {
        if (args.length != 0) {
            throw new IllegalArgumentException("인자 없이 loginSeed 명령을 실행해 주세요.");
        }
        try (var context = new SpringApplicationBuilder(PortalApplication.class)
                .profiles("login-seed")
                .web(WebApplicationType.NONE)
                .run()) {
            var result = context.getBean(LoginSeedService.class).apply();
            System.out.printf("로그인 테스트 데이터 입력: 조직 %d, 영역 %d, 사용자 %d개 신규 생성%n",
                    result.orgUnitIds().size(), result.areaIds().size(), result.userIds().size());
        }
    }
}
