package com.team1.portal.global.seed;

import com.team1.portal.PortalApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

public final class DevelopmentSeedCommand {
    // 별도 main으로만 실행하는 개발용 통합 시드 진입점
    private DevelopmentSeedCommand() {
    }

    // 통합 시드 서비스를 한 번 실행하고 입력 결과를 출력한 뒤 종료
    public static void main(String[] args) {
        if (args.length != 0) {
            throw new IllegalArgumentException("인자 없이 developmentSeed 명령을 실행해 주세요.");
        }
        try (var context = new SpringApplicationBuilder(PortalApplication.class)
                .profiles("development-seed")
                .web(WebApplicationType.NONE)
                .run()) {
            var result = context.getBean(DevelopmentSeedService.class).apply();
            System.out.printf(
                    "개발 데이터 입력: 사업 %d, 조직 %d, 영역 %d, 사용자 %d개 신규 생성 (기존 사업 %d개 동기화), 공휴일 %d개 반영%n",
                    result.references().businessIds().size(),
                    result.references().orgUnitIds().size(),
                    result.references().areaIds().size(),
                    result.references().userIds().size(),
                    result.references().existingBusinessCount(),
                    result.references().holidayCount()
            );
            System.out.printf(
                    "템플릿 %d개 반영, 과정 %d개·할 일 %d개·처리 이력 %d개 신규 입력%n",
                    result.courses().templateCount(), result.courses().createdCourses(),
                    result.courses().createdTasks(), result.courses().importedLogs()
            );
            System.out.printf(
                    "NLP 문서 %d개·Q&A %d개 반영 (PDF 색인은 별도 필요)%n",
                    result.nlp().documentCount(), result.nlp().qaCount()
            );
            System.out.printf(
                    "NLP 의도 %d개·예시 질문 %d개 반영%n",
                    result.nlp().intentCount(), result.nlp().exampleCount()
            );
            result.courses().warnings().forEach(warning -> System.out.println("시드 안내: " + warning));
        }
    }
}
