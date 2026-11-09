package com.team1.portal.global.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.tags.Tag;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@SecurityScheme(name = "sessionCookie", type = SecuritySchemeType.APIKEY,
        in = SecuritySchemeIn.COOKIE, paramName = "JSESSIONID",
        description = "시험 로그인 후 브라우저가 자동 전송하는 세션 쿠키")
@Configuration
public class OpenApiConfig {
    // Swagger 첫 화면에 현재 제공 API와 테스트 순서 안내
    @Bean
    public OpenAPI portalOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Automation Portal API")
                        .version("v1")
                        .description("""
                                ### 실행 순서
                                1. **인증 → 시험 로그인**에서 개발용 계정으로 로그인합니다.
                                2. **현재 로그인 사용자 조회**에서 계정 상태와 역할을 확인합니다.
                                3. 관리자는 **선택 목록**에서 실제 사업·영역 ID를 확인합니다.
                                4. 확인한 ID로 **템플릿** 등록·목록·상세 조회를 테스트합니다.
                                5. **과정**에서 등록하면 해당 사업 템플릿으로 할 일이 자동 생성됩니다.

                                같은 브라우저에서는 로그인 세션 쿠키를 자동 전송합니다.
                                Authorize에 쿠키 값이나 비밀번호를 직접 넣을 필요는 없습니다.
                                공통 시험 비밀번호는 공유된 개발 환경 설정을 확인하세요.

                                요청 예시의 ID는 설명용입니다. 선택 목록에서 반환된 실제 ID로 바꾸세요.
                                현재 선택 목록·템플릿·과정 API는 관리자만 사용할 수 있습니다.
                                할 일 목록·상세는 **할 일**에서 조회합니다. 완료·확인과 기존 과정 배정 교체는 아직 미구현입니다.
                                """))
                .tags(List.of(
                        new Tag()
                                .name("인증")
                                .description("시험 로그인·현재 사용자·로그아웃"),
                        new Tag()
                                .name("선택 목록")
                                .description("관리자 등록 화면의 사업·조직·영역 선택"),
                        new Tag()
                                .name("템플릿")
                                .description("관리자 업무 템플릿 등록·조회"),
                        new Tag()
                                .name("과정")
                                .description("관리자 과정 등록·조회와 할 일 자동 생성"),
                        new Tag()
                                .name("할 일")
                                .description("권한 범위에 따른 할 일 목록·상세 조회")
                ));
    }
}
