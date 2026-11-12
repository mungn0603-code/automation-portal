package com.team1.portal.global.seed;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("development-seed")
@RequiredArgsConstructor
public class DevelopmentSeedService {
    private final ReferenceSeedService references;
    private final CourseSeedService courses;
    private final NlpSeedService nlp;

    // 원본을 먼저 검증하고 기준 데이터·과정·처리 이력을 단일 트랜잭션으로 입력
    @Transactional
    public Result apply() {
        ReferenceSeedCsv.validate();
        var businesses = ReferenceSeedCsv.businesses();
        var holidays = ReferenceSeedCsv.holidays();
        var templates = CourseSeedCsv.templates();
        var courseRows = CourseSeedCsv.courses();
        var logs = CourseSeedCsv.logs();
        var referenceResult = references.apply(businesses, holidays);
        var courseResult = courses.apply(templates, courseRows, logs);
        return new Result(referenceResult, courseResult, nlp.apply());
    }

    public record Result(
            ReferenceSeedService.Result references, // 기준 데이터 입력 결과

            CourseSeedService.Result courses, // 과정·할 일·처리 이력 입력 결과

            NlpSeedService.Result nlp // 문서·Q&A·의도·예시 입력 결과
    ) {
    }
}
