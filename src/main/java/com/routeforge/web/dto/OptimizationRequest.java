package com.routeforge.web.dto;

import com.routeforge.domain.plan.PlanContent;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OptimizationRequest(
        @NotNull @PositiveOrZero Long routingRevision,
        @NotBlank @Size(max = 120) String matrixSource,
        Instant matrixRetrievedAt,
        @NotNull @Size(min = 2, max = MAX_LOCATIONS) List<@NotNull UUID> locationIds,
        @NotNull @Size(min = 2, max = MAX_LOCATIONS)
        List<@NotNull @Size(min = 2, max = MAX_LOCATIONS) List<@NotNull @Valid Leg>> costs) {
    private static final int MAX_LOCATIONS = PlanContent.MAX_STOPS + 1;
    // Leave room for summing a full fleet's legs and service times.
    private static final long MAX_LEG_VALUE = Long.MAX_VALUE / 32;

    public TravelMatrix toMatrix() {
        TravelCost[][] costsByOrigin = new TravelCost[costs.size()][];
        for (int i = 0; i < costs.size(); i++) {
            costsByOrigin[i] = costs.get(i).stream().map(Leg::toDomain).toArray(TravelCost[]::new);
        }
        return new TravelMatrix(locationIds, costsByOrigin);
    }

    public record Leg(@NotNull @PositiveOrZero BigDecimal driveMillis, @NotNull @PositiveOrZero BigDecimal distanceMeters) {
        TravelCost toDomain() {
            return new TravelCost(Duration.ofMillis(wholeNumber(driveMillis, "driveMillis")),
                    wholeNumber(distanceMeters, "distanceMeters"));
        }
    }

    private static long wholeNumber(BigDecimal value, String field) {
        try {
            long whole = value.longValueExact();
            if (whole < 0 || whole > MAX_LEG_VALUE) {
                throw new ArithmeticException();
            }
            return whole;
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException(field + " must be a whole number between 0 and " + MAX_LEG_VALUE, error);
        }
    }
}
