package com.routeforge.persistence.entity;

import com.routeforge.application.planning.SavedPlan;
import com.routeforge.domain.plan.PlanContent;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "delivery_plans")
public class PlanEntity {
    @Id
    private UUID id;
    @Version
    private Long version;
    @Column(nullable = false, length = 120)
    private String name;
    @Column(nullable = false)
    private Instant createdAt;
    @Column(nullable = false)
    private Instant updatedAt;
    @Column(nullable = false)
    private long routingRevision;
    @OneToOne(fetch = FetchType.LAZY, optional = false, cascade = CascadeType.ALL)
    @JoinColumn(name = "depot_id", nullable = false, unique = true)
    private DepotEntity depot;
    @OneToMany(mappedBy = "plan", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sortOrder ASC")
    private List<PlanDriverEntity> drivers = new ArrayList<>();
    @OneToMany(mappedBy = "plan", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sortOrder ASC")
    private List<PlanStopEntity> stops = new ArrayList<>();
    @OneToOne(fetch = FetchType.LAZY, cascade = CascadeType.ALL, orphanRemoval = true)
    @JoinColumn(name = "optimization_id", unique = true)
    private SavedOptimizationEntity optimization;

    protected PlanEntity() {}

    public PlanEntity(PlanContent content, Instant now) {
        id = UUID.randomUUID();
        name = content.name();
        createdAt = now;
        updatedAt = now;
        depot = new DepotEntity(content.depot());
        replaceDrivers(content.drivers());
        replaceStops(content.stops());
    }

    public void update(PlanContent content, Instant now) {
        if (!content().hasSameRoutingInputs(content)) {
            optimization = null;
            routingRevision++;
        }
        name = content.name();
        depot.update(content.depot());
        replaceDrivers(content.drivers());
        replaceStops(content.stops());
        updatedAt = now;
    }

    private void replaceDrivers(List<PlanContent.Driver> updates) {
        List<PlanDriverEntity> ordered = new ArrayList<>();
        for (PlanContent.Driver update : updates) {
            int position = ordered.size();
            if (update.id() == null) {
                ordered.add(new PlanDriverEntity(this, update, position));
            } else {
                PlanDriverEntity driver = drivers.stream().filter(existing -> update.id().equals(existing.id()))
                        .findFirst().orElseThrow(() -> new IllegalArgumentException("Driver does not belong to this plan: " + update.id()));
                driver.update(update, position);
                ordered.add(driver);
            }
        }
        drivers.clear();
        drivers.addAll(ordered);
    }

    private void replaceStops(List<PlanContent.Stop> updates) {
        List<PlanStopEntity> ordered = new ArrayList<>();
        for (PlanContent.Stop update : updates) {
            int position = ordered.size();
            if (update.id() == null) {
                ordered.add(new PlanStopEntity(this, update, position));
            } else {
                PlanStopEntity stop = stops.stream().filter(existing -> update.id().equals(existing.id()))
                        .findFirst().orElseThrow(() -> new IllegalArgumentException("Stop does not belong to this plan: " + update.id()));
                stop.update(update, position);
                ordered.add(stop);
            }
        }
        stops.clear();
        stops.addAll(ordered);
    }

    private PlanContent content() {
        return new PlanContent(name, depot.location(), drivers.stream().map(PlanDriverEntity::toDomain).toList(),
                stops.stream().map(PlanStopEntity::toDomain).toList());
    }

    public void saveOptimization(SavedPlan.Estimate estimate) {
        optimization = new SavedOptimizationEntity(routingRevision, estimate);
        updatedAt = estimate.calculatedAt();
    }

    public SavedPlan toDomain() {
        PlanContent content = content();
        SavedPlan.Estimate estimate = optimization == null ? null : optimization.toDomain(depot.id(), routingRevision, content);
        return new SavedPlan(id, depot.id(), content, routingRevision, createdAt, updatedAt, estimate);
    }
}
