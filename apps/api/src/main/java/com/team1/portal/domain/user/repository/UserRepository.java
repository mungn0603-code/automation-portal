package com.team1.portal.domain.user.repository;

import com.team1.portal.domain.user.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.UserRoleType;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long>, JpaSpecificationExecutor<User> {
    // 같은 사용자의 동시 승인·설정 변경을 직렬화한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id")
    Optional<User> findLockedById(@Param("id") Long id);

    // 사용자 본문이 바뀌지 않는 역할·영역 변경도 현재 버전을 확인하며 증가시킨다.
    @Modifying
    @Query("update User u set u.version = u.version + 1 where u.id = :id and u.version = :version")
    int incrementSettingsVersion(@Param("id") Long id, @Param("version") long version);

    // 복수 관리자 역할이 있어도 활성 관리자 사용자를 한 번씩 센다.
    @Query("""
            select count(u) from User u where u.status = com.team1.portal.domain.user.entity.UserStatus.ACTIVE
              and exists (select r.id from UserRole r where r.user.id = u.id
                          and r.role = com.team1.portal.domain.user.entity.UserRoleType.ADMIN)
            """)
    long countActiveAdministrators();

    // 관리 목록의 페이지·건수 조건을 통일하고 현재 소속 조직을 함께 읽는다.
    @Override
    @EntityGraph(attributePaths = "orgUnit")
    Page<User> findAll(Specification<User> filter, Pageable pageable);

    Optional<User> findByEmail(String email);

    // CSV의 이메일을 일괄 해석하며 비활성·승인 대기 계정도 오류 판별에 포함
    java.util.List<User> findAllByEmailIn(java.util.Collection<String> emails);

    // 같은 조직·영역의 활성 담당자만 검색. EXISTS로 복수 역할의 중복 행 방지
    @Query("""
            SELECT u FROM User u
            WHERE u.status = :status
              AND u.orgUnit.id = :orgUnitId
              AND EXISTS (
                  SELECT r.id FROM UserRole r
                  WHERE r.user.id = u.id AND r.role = :role AND r.orgUnit.id = :orgUnitId
              )
              AND EXISTS (
                  SELECT a.user.id FROM UserArea a
                  WHERE a.user.id = u.id AND a.area.id = :areaId
              )
              AND (:keyword = '' OR LOCATE(:keyword, LOWER(u.name)) > 0
                   OR LOCATE(:keyword, LOWER(u.email)) > 0)
            """)
    Page<User> findAssigneeCandidates(
            @Param("orgUnitId") Long orgUnitId, // 과정에 지정할 조직
            @Param("areaId") Long areaId, // 배정할 업무 영역
            @Param("status") UserStatus status, // 서비스에서 ACTIVE로 고정
            @Param("role") UserRoleType role, // 서비스에서 ASSIGNEE로 고정
            @Param("keyword") String keyword, // 소문자로 정규화한 이름·이메일 검색어
            Pageable pageable // 이름·ID 정렬 및 페이지 조건
    );

    // 등록 시 후보 조건을 다시 검사하고 요청한 사용자만 반환
    @Query("""
            SELECT u FROM User u
            WHERE u.id IN :userIds AND u.status = :status AND u.orgUnit.id = :orgUnitId
              AND EXISTS (
                  SELECT r.id FROM UserRole r
                  WHERE r.user.id = u.id AND r.role = :role AND r.orgUnit.id = :orgUnitId
              )
              AND EXISTS (
                  SELECT a.user.id FROM UserArea a
                  WHERE a.user.id = u.id AND a.area.id = :areaId
              )
            """)
    java.util.List<User> findEligibleAssignees(
            @Param("userIds") java.util.Collection<Long> userIds, // 요청에서 중복을 검사한 담당자 ID
            @Param("orgUnitId") Long orgUnitId, // 과정 조직
            @Param("areaId") Long areaId, // 배정 영역
            @Param("status") UserStatus status, // ACTIVE로 고정
            @Param("role") UserRoleType role // ASSIGNEE로 고정
    );

    // 같은 이메일이 동시에 들어와도 첫 INSERT만 성공. 트랜잭션을 실패 상태로 만들지 않음
    @Modifying
    @Query(value = """
            INSERT INTO users (email, name, status, org_unit_id, created_at, updated_at)
            VALUES (:email, :name, 'PENDING', NULL, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            ON CONFLICT (email) DO NOTHING
            """, nativeQuery = true)
    int insertPendingIfAbsent(@Param("email") String email, @Param("name") String name);
}
