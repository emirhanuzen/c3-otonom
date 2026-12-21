package com.otonomc3.core.operation.persistence;

import java.util.List;
import java.util.Optional;

import com.otonomc3.core.operation.service.OperationEventType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OperationEventRepository extends JpaRepository<OperationEventEntity, Long> {

	/** Newest first. */
	List<OperationEventEntity> findByOperationIdOrderByAtDescIdDesc(Long operationId, Limit limit);

	Optional<OperationEventEntity> findFirstByRefIdAndTypeOrderByIdDesc(String refId, OperationEventType type);

}
