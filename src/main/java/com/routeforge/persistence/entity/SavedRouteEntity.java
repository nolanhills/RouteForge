package com.routeforge.persistence.entity;

import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.domain.routing.TravelCost;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "saved_driver_routes")
class SavedRouteEntity {
    @Id
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "optimization_id", nullable = false)
    private SavedOptimizationEntity optimization;
    @Column(nullable = false)
    private UUID driverId;
    @Column(nullable = false)
    private boolean heuristic;
    @Column(nullable = false)
    private int sortOrder;
    @Column(nullable = false)
    private long driveMillis;
    @Column(nullable = false)
    private long distanceMeters;
    @Column(nullable = false)
    private long serviceMillis;
    @ElementCollection
    @CollectionTable(name = "saved_route_stops", joinColumns = @JoinColumn(name = "route_id"))
    @OrderColumn(name = "stop_index")
    @Column(name = "stop_id", nullable = false)
    private List<UUID> stopIds = new ArrayList<>();

    protected SavedRouteEntity() {}

    SavedRouteEntity(SavedOptimizationEntity optimization, DriverRoute route, boolean heuristic, int sortOrder) {
        id = UUID.randomUUID();
        this.optimization = optimization;
        driverId = route.driverId();
        this.heuristic = heuristic;
        this.sortOrder = sortOrder;
        driveMillis = route.driving().driveTime().toMillis();
        distanceMeters = route.driving().distanceMeters();
        serviceMillis = route.serviceTime().toMillis();
        stopIds.addAll(route.stopIds());
    }

    boolean heuristic() {
        return heuristic;
    }

    DriverRoute toDomain(UUID depotId) {
        return new DriverRoute(driverId, depotId, stopIds, new TravelCost(Duration.ofMillis(driveMillis), distanceMeters),
                Duration.ofMillis(serviceMillis));
    }
}
