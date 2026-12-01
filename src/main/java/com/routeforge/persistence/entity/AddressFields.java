package com.routeforge.persistence.entity;

import com.routeforge.domain.plan.PlanAddress;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
class AddressFields {
    @Column(nullable = false, length = 500)
    private String address;
    private Double latitude;
    private Double longitude;
    @Column(length = 100)
    private String provider;
    @Column(length = 255)
    private String providerLocationId;

    protected AddressFields() {}

    AddressFields(PlanAddress location) {
        address = location.address();
        latitude = location.latitude();
        longitude = location.longitude();
        provider = location.provider();
        providerLocationId = location.providerLocationId();
    }

    PlanAddress toDomain() {
        return new PlanAddress(address, latitude, longitude, provider, providerLocationId);
    }
}
