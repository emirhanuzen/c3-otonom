package com.otonomc3.core.operation.persistence;

import java.io.Serializable;

import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;

/** The primary key of {@link OperationDroneEntity}. */
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class OperationDroneKey implements Serializable {

	private Long operationId;
	private Integer droneId;

}
