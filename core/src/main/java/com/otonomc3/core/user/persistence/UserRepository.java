package com.otonomc3.core.user.persistence;

import java.util.List;
import java.util.Optional;

import com.otonomc3.core.security.Role;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<UserEntity, Long> {

	List<UserEntity> findAllByOrderByUsernameAsc();

	Optional<UserEntity> findByUsername(String username);

	boolean existsByUsername(String username);

	/** Locked until the caller's transaction ends, so that attempts at the same time are all counted. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT u FROM UserEntity u WHERE u.username = :username")
	Optional<UserEntity> findByUsernameForUpdate(@Param("username") String username);

	/** Locked in id order, so that two administrators cannot take the last one's rights away at once. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT u FROM UserEntity u WHERE u.role = :role ORDER BY u.id")
	List<UserEntity> findByRoleForUpdate(@Param("role") Role role);

}
