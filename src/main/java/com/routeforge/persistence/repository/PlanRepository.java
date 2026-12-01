package com.routeforge.persistence.repository;

import com.routeforge.persistence.entity.PlanEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

/** One repository owns the plan and all its dependent rows. */
public interface PlanRepository extends JpaRepository<PlanEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select plan from PlanEntity plan where plan.id = :id")
    Optional<PlanEntity> findForUpdate(@Param("id") UUID id);
}
