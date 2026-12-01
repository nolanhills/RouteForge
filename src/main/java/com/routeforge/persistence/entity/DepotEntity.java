package com.routeforge.persistence.entity;

import com.routeforge.domain.plan.PlanAddress;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "plan_depots")
class DepotEntity {
    @Id
    private UUID id;
    @Embedded
    private AddressFields location;

    protected DepotEntity() {}

    DepotEntity(PlanAddress location) {
        id = UUID.randomUUID();
        update(location);
    }

    void update(PlanAddress address) {
        location = new AddressFields(address);
    }

    UUID id() {
        return id;
    }

    PlanAddress location() {
        return location.toDomain();
    }
}
