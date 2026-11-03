package com.team1.portal.global.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeIn;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@SecurityScheme(name = "sessionCookie", type = SecuritySchemeType.APIKEY,
        in = SecuritySchemeIn.COOKIE, paramName = "JSESSIONID",
        description = "시험 로그인 후 브라우저가 자동 전송하는 세션 쿠키")
@Configuration
public class OpenApiConfig {
    @Bean
    public OpenAPI portalOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Automation Portal API")
                        .version("v1")
                        .description("Automation Portal 1팀 백엔드 API"));
    }
}
