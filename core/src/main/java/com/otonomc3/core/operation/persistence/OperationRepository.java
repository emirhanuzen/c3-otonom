package com.otonomc3.core.operation.persistence;

import java.util.List;
import java.util.Optional;

import com.otonomc3.core.operation.service.OperationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OperationRepository extends JpaRepository<OperationEntity, Long> {

	List<OperationEntity> findAllByOrderByIdAsc();

	List<OperationEntity> findByStatusOrderByIdAsc(OperationStatus status);

	/** Reads the operation and locks its row until the caller's transaction ends. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("SELECT o FROM OperationEntity o WHERE o.id = :id")
	Optional<OperationEntity> findByIdForUpdate(@Param("id") long id);

}
