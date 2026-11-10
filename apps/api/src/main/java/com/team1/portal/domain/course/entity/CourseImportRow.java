package com.team1.portal.domain.course.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Objects;

@Entity
@Table(name = "course_import_rows")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CourseImportRow {

    public enum Disposition {
        ADDED,
        CHANGED,
        UNCHANGED,
        ERROR
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_id", nullable = false, updatable = false)
    private CourseImportJob job;

    @Column(name = "row_number", nullable = false, updatable = false)
    private int rowNumber;

    @Column(name = "external_key", updatable = false, columnDefinition = "text")
    private String externalKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private Disposition disposition;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "normalized_input", nullable = false, updatable = false, columnDefinition = "jsonb")
    private String normalizedInput;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "preview_result", nullable = false, updatable = false, columnDefinition = "jsonb")
    private String previewResult;

    // 잘못된 외부 키도 잘라내지 않고 행별 정규화 입력·오류·경고를 그대로 보존
    public CourseImportRow(
            CourseImportJob job, // 이 행이 속한 가져오기 작업
            int rowNumber, // 헤더를 1로 하는 CSV 레코드 번호
            String externalKey, // 오류 행에서는 빈 값·초과 길이도 보존
            Disposition disposition, // 추가·변경·그대로·오류 판정
            String normalizedInput, // 열 이름 기준 정규화 입력의 JSON 객체
            String previewResult // 변경 전후·오류·경고를 직렬화한 JSON 객체
    ) {
        if (rowNumber < 2) {
            throw new IllegalArgumentException("CSV 데이터 행 번호는 2 이상이어야 합니다.");
        }
        this.job = Objects.requireNonNull(job);
        this.rowNumber = rowNumber;
        this.externalKey = externalKey;
        this.disposition = Objects.requireNonNull(disposition);
        this.normalizedInput = Objects.requireNonNull(normalizedInput);
        this.previewResult = Objects.requireNonNull(previewResult);
    }
}
