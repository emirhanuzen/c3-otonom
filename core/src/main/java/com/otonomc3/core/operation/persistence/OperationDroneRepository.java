package com.otonomc3.core.operation.persistence;

import java.util.Collection;
import java.util.List;

import com.otonomc3.core.operation.service.OperationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OperationDroneRepository extends JpaRepository<OperationDroneEntity, OperationDroneKey> {

	List<OperationDroneEntity> findByOperationIdOrderByDroneIdAsc(Long operationId);

	List<OperationDroneEntity> findByOperationIdInOrderByDroneIdAsc(Collection<Long> operationIds);

	List<OperationDroneEntity> findByMissionId(Long missionId);

	List<OperationDroneEntity> findByDroneId(Integer droneId);

	/** A drone that is in another operation. */
	interface Busy {

		Integer getDroneId();

		String getOperationName();

	}

	/** Which of the drones are in an operation of one of these statuses other than the given one. */
	@Query("""
			SELECT d.droneId AS droneId, o.name AS operationName
			FROM OperationDroneEntity d JOIN OperationEntity o ON o.id = d.operationId
			WHERE d.droneId IN :droneIds AND o.id <> :operationId AND o.status IN :statuses
			ORDER BY d.droneId, o.id
			""")
	List<Busy> findBusy(@Param("droneIds") Collection<Integer> droneIds, @Param("operationId") long operationId,
			@Param("statuses") Collection<OperationStatus> statuses);

	/** The operations of one of these statuses the drone is in. */
	@Query("""
			SELECT o.id FROM OperationDroneEntity d JOIN OperationEntity o ON o.id = d.operationId
			WHERE d.droneId = :droneId AND o.status IN :statuses
			ORDER BY o.id
			""")
	List<Long> findOperationIds(@Param("droneId") int droneId,
			@Param("statuses") Collection<OperationStatus> statuses);

	/**
	 * Waits for and takes a lock held until the caller's transaction ends, so that only one transaction
	 * at a time checks and changes which drones are in running operations (the operations' own row locks
	 * do not keep two of them from taking the same drone at once).
	 */
	@Query(value = "SELECT CAST(pg_advisory_xact_lock(:key) AS text)", nativeQuery = true)
	String lockMembership(@Param("key") long key);

}
