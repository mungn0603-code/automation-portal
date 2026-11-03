package com.team1.portal.domain.user.repository;

import com.team1.portal.domain.user.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);

    // 같은 이메일이 동시에 들어와도 첫 INSERT만 성공. 트랜잭션을 실패 상태로 만들지 않음
    @Modifying
    @Query(value = """
            INSERT INTO users (email, name, status, org_unit_id, created_at, updated_at)
            VALUES (:email, :name, 'PENDING', NULL, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
            ON CONFLICT (email) DO NOTHING
            """, nativeQuery = true)
    int insertPendingIfAbsent(@Param("email") String email, @Param("name") String name);
}
