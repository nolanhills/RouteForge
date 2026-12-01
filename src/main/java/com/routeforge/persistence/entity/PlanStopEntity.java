package com.routeforge.persistence.entity;

import com.routeforge.domain.plan.PlanContent;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "plan_stops")
class PlanStopEntity {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "plan_id", nullable = false)
    private PlanEntity plan;
    @Embedded
    private AddressFields location;
    @Column(length = 120)
    private String label;
    @Column(nullable = false)
    private int sortOrder;

    protected PlanStopEntity() {}

    PlanStopEntity(PlanEntity plan, PlanContent.Stop stop, int sortOrder) {
        id = UUID.randomUUID();
        this.plan = plan;
        update(stop, sortOrder);
    }

    void update(PlanContent.Stop stop, int sortOrder) {
        location = new AddressFields(stop.location());
        label = stop.label();
        this.sortOrder = sortOrder;
    }

    UUID id() {
        return id;
    }

    PlanContent.Stop toDomain() {
        return new PlanContent.Stop(id, location.toDomain(), label);
    }
}
