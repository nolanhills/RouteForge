package com.routeforge.web.dto;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

public record PlanRequest(
        @NotBlank @Size(max = 120) String name,
        @NotNull @Valid Address depot,
        @NotNull @Size(min = 1, max = PlanContent.MAX_DRIVERS) List<@NotNull @Valid Driver> drivers,
        @NotNull @Size(min = 1, max = PlanContent.MAX_STOPS) List<@NotNull @Valid Stop> stops) {

    public PlanContent toDomain() {
        return new PlanContent(name, depot.toDomain(),
                drivers.stream().map(driver -> new PlanContent.Driver(driver.id(), driver.name())).toList(),
                stops.stream().map(stop -> new PlanContent.Stop(stop.id(), stop.location().toDomain(), stop.label())).toList());
    }

    public record Address(
            @NotBlank @Size(max = 500) String address,
            Double latitude,
            Double longitude,
            @Size(max = 100) String provider,
            @Size(max = 255) String providerLocationId) {
        public static Address from(PlanAddress location) {
            return new Address(location.address(), location.latitude(), location.longitude(),
                    location.provider(), location.providerLocationId());
        }

        PlanAddress toDomain() {
            return new PlanAddress(address, latitude, longitude, provider, providerLocationId);
        }
    }

    public record Driver(UUID id, @NotBlank @Size(max = 120) String name) {}

    public record Stop(UUID id, @NotNull @Valid Address location, @Size(max = 120) String label) {}
}
