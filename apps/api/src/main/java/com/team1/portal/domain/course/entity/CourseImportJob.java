package com.team1.portal.domain.course.entity;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.user.entity.User;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

@Entity
@Table(name = "course_import_jobs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CourseImportJob {

    public enum Status {
        PREVIEW,
        APPLIED,
        CANCELLED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "business_id", nullable = false, updatable = false)
    private Business business;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false, updatable = false)
    private User createdBy;

    @Column(name = "file_name", nullable = false, updatable = false, length = 255)
    private String fileName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.PREVIEW;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, updatable = false, columnDefinition = "jsonb")
    private String summary;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "validation_snapshot", nullable = false, updatable = false, columnDefinition = "jsonb")
    private String validationSnapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "missing_courses", nullable = false, updatable = false, columnDefinition = "jsonb")
    private String missingCourses;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "required_warning_keys", nullable = false, updatable = false, columnDefinition = "jsonb")
    private List<String> requiredWarningKeys;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Version
    private long version;

    @Column(name = "applied_at")
    private Instant appliedAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "applied_by")
    private User appliedBy;

    @Column(name = "apply_request_version")
    private Long applyRequestVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "confirmed_warning_keys", columnDefinition = "jsonb")
    private List<String> confirmedWarningKeys;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private String result;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cancelled_by")
    private User cancelledBy;

    // 과정·업무를 수정하지 않고 검증된 미리보기와 비교 기준을 보존
    public CourseImportJob(
            Business business, // 선택한 사업
            User createdBy, // 인증으로 확인한 업로드 관리자
            String fileName, // 업로드 파일의 표시용 이름
            String summary, // 건수 요약을 직렬화한 JSON 객체
            String validationSnapshot, // 적용 직전 재검증에 사용할 버전·조건의 JSON 객체
            String missingCourses, // 이번 파일에 없는 과정의 JSON 배열
            List<String> requiredWarningKeys, // 사용자가 확인해야 할 작업 내 고유 경고 키
            Instant createdAt // 서버 Clock으로 기록한 생성 시각
    ) {
        this.business = Objects.requireNonNull(business);
        this.createdBy = Objects.requireNonNull(createdBy);
        this.fileName = displayFileName(fileName);
        this.summary = Objects.requireNonNull(summary);
        this.validationSnapshot = Objects.requireNonNull(validationSnapshot);
        this.missingCourses = Objects.requireNonNull(missingCourses);
        this.requiredWarningKeys = List.copyOf(requiredWarningKeys);
        if (new HashSet<>(requiredWarningKeys).size() != requiredWarningKeys.size()) {
            throw new IllegalArgumentException("미리보기 경고 키는 중복될 수 없습니다.");
        }
        this.createdAt = Objects.requireNonNull(createdAt);
    }

    // 실제 변경 트랜잭션 안에서 적용 요청·결과를 확정하고 재전송 기준 보존
    public void apply(
            long requestVersion, // 최초 적용 요청의 가져오기 작업 version
            List<String> warningKeys, // 이번 요청에서 확인한 경고 키
            User actor, // 실제 적용한 관리자
            Instant at, // 실제 적용 시각
            String result // 실제 반영 건수를 직렬화한 JSON 객체
    ) {
        requirePreview(requestVersion);
        if (!sameWarningKeys(warningKeys, requiredWarningKeys)) {
            throw new IllegalArgumentException("미리보기의 모든 경고를 확인해야 합니다.");
        }
        Objects.requireNonNull(actor);
        Objects.requireNonNull(at);
        Objects.requireNonNull(result);
        status = Status.APPLIED;
        applyRequestVersion = requestVersion;
        confirmedWarningKeys = List.copyOf(requiredWarningKeys);
        appliedBy = actor;
        appliedAt = at;
        this.result = result;
    }

    // 같은 요청의 재전송인지 비교하고 현재 과정 값으로 과거 결과를 바꾸지 않음
    public boolean matchesApplication(long requestVersion, List<String> warningKeys) {
        return status == Status.APPLIED && Objects.equals(applyRequestVersion, requestVersion)
                && sameWarningKeys(warningKeys, confirmedWarningKeys);
    }

    // 아직 적용하지 않은 작업만 취소하고 실제 과정·업무에는 영향 없음
    public void cancel(long requestVersion, User actor, Instant at) {
        requirePreview(requestVersion);
        Objects.requireNonNull(actor);
        Objects.requireNonNull(at);
        status = Status.CANCELLED;
        cancelledBy = actor;
        cancelledAt = at;
    }

    // 호출자가 경고 목록을 변경해 저장된 재전송 기준을 바꾸지 못하게 복사
    public List<String> getRequiredWarningKeys() {
        return List.copyOf(requiredWarningKeys);
    }

    // 적용 전의 null과 적용 후의 확인 목록을 구분해 반환
    public List<String> getConfirmedWarningKeys() {
        return confirmedWarningKeys == null ? null : List.copyOf(confirmedWarningKeys);
    }

    // 서비스의 잠금·권한 검사와 별개로 종료 상태와 오래된 version의 변경 방지
    private void requirePreview(long requestVersion) {
        if (status != Status.PREVIEW || requestVersion != version) {
            throw new IllegalStateException("변경할 수 없는 가져오기 작업입니다.");
        }
    }

    // 경고 확인 순서는 무시하되 중복·누락·알 수 없는 키는 거부
    private static boolean sameWarningKeys(List<String> actual, List<String> expected) {
        return actual != null && expected != null && actual.size() == expected.size()
                && new HashSet<>(actual).equals(new HashSet<>(expected));
    }

    // 운영체제 경로를 제거한 표시용 파일명만 보존
    private static String displayFileName(String original) {
        var normalized = Objects.requireNonNull(original).replace('\\', '/');
        var name = normalized.substring(normalized.lastIndexOf('/') + 1).strip();
        if (name.isEmpty() || name.length() > 255 || name.indexOf('\0') >= 0
                || name.equals(".") || name.equals("..")) {
            throw new IllegalArgumentException("가져오기 파일 이름을 확인해 주세요.");
        }
        return name;
    }
}
