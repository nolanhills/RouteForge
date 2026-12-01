package com.routeforge.persistence.entity;

import com.routeforge.domain.plan.PlanContent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "plan_drivers")
class PlanDriverEntity {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "plan_id", nullable = false)
    private PlanEntity plan;
    @Column(nullable = false, length = 120)
    private String name;
    @Column(nullable = false)
    private int sortOrder;

    protected PlanDriverEntity() {}

    PlanDriverEntity(PlanEntity plan, PlanContent.Driver driver, int sortOrder) {
        id = UUID.randomUUID();
        this.plan = plan;
        update(driver, sortOrder);
    }

    void update(PlanContent.Driver driver, int sortOrder) {
        name = driver.name();
        this.sortOrder = sortOrder;
    }

    UUID id() {
        return id;
    }

    PlanContent.Driver toDomain() {
        return new PlanContent.Driver(id, name);
    }
}
