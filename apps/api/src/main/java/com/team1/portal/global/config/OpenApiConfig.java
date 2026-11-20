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
@SecurityScheme(name = "integrationBearer", type = SecuritySchemeType.HTTP, scheme = "bearer",
        description = "과정별 할 일 요약 조회에 사용하는 서비스 토큰")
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
                                선택 목록·템플릿 등록과 과정 등록은 관리자 권한이 필요합니다.
                                과정 일정·담당 배정과 할 일 처리는 각 API에 안내된 역할·범위에 따라 이용합니다.

                                **할 일**에서 조회·완료·확인·취소와 상시 메모를 이용합니다.
                                **물어보기**에서 질문하고, 관리자는 **물어보기 관리**에서 지식 원본과 질문 기록을 관리합니다.
                                **문서 관리**에서 PDF 등록·열람과 색인·삭제 정리 상태를 확인합니다.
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
                                .description("과정 등록·조회·기본 정보 수정·변경 이력"),
                        new Tag()
                                .name("할 일")
                                .description("할 일 조회·완료·확인·취소·상시 메모"),
                        new Tag()
                                .name("과정 일정")
                                .description("과정 일정 변경·재계산"),
                        new Tag()
                                .name("과정 담당 배정")
                                .description("배정 조회·공동 담당자 교체"),
                        new Tag()
                                .name("과정 CSV 가져오기")
                                .description("CSV 미리보기·적용·취소"),
                        new Tag()
                                .name("물어보기")
                                .description("질문·되묻기 선택 알림"),
                        new Tag()
                                .name("물어보기 관리")
                                .description("질문 기록·보관 정책·의도·Q&A·지식 반영"),
                        new Tag()
                                .name("문서 관리")
                                .description("PDF 등록·목록·열람·삭제·색인 재시도")
                ));
    }
}
