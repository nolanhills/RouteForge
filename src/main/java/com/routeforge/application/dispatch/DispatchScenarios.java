package com.routeforge.application.dispatch;

import com.routeforge.application.planning.PlanFailure;
import com.routeforge.application.planning.PlanService;
import com.routeforge.application.planning.ProviderPlanningService;
import com.routeforge.application.planning.ProviderPlanningService.DispatchRoute;
import com.routeforge.application.planning.ProviderPlanningService.DynamicRouting;
import com.routeforge.application.planning.SavedPlan;
import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.domain.routing.DriverRoute;
import com.routeforge.provider.GeoPoint;
import com.routeforge.simulation.DispatchSimulation.Assignment;
import com.routeforge.simulation.DispatchSimulation.Leg;
import com.routeforge.simulation.DispatchSimulation.RouteResolver;
import com.routeforge.simulation.DispatchSimulation.Scenario;
import com.routeforge.simulation.DispatchSimulation.Stop;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static java.util.function.Function.identity;
import static java.util.stream.Collectors.toMap;

/** Builds an independent shift from a saved plan and its proposed routes. */
@Service
public class DispatchScenarios {
    private final PlanService plans;
    private final ProviderPlanningService routing;

    public DispatchScenarios(PlanService plans, ProviderPlanningService routing) {
        this.plans = plans;
        this.routing = routing;
    }

    public List<PlanOption> list() {
        return plans.list().stream().filter(plan -> plan.optimization() != null)
                .map(plan -> new PlanOption(plan.id(), plan.content().name())).toList();
    }

    public PreparedScenario load(UUID id) {
        SavedPlan plan = plans.get(id);
        if (plan.optimization() == null) {
            throw new PlanFailure(PlanFailure.Kind.OPTIMIZATION_MISSING,
                    "Optimize this plan in Planner before loading it in Dispatch.");
        }
        validateAssignments(plan);

        Stop depot = stop(plan.depotId(), "Depot", plan.content().depot());
        Map<UUID, Stop> stops = new HashMap<>();
        stops.put(depot.id(), depot);
        for (PlanContent.Stop delivery : plan.content().stops()) {
            String name = delivery.label() == null ? delivery.location().address() : delivery.label();
            stops.put(delivery.id(), stop(delivery.id(), name, delivery.location()));
        }
        var prepared = routing.prepareDispatchRoutes(plan);
        Map<UUID, DispatchRoute> routes = prepared.routes().stream()
                .collect(toMap(DispatchRoute::driverId, identity()));
        List<Assignment> assignments = plan.content().drivers().stream().map(driver -> new Assignment(
                driver.id(), driver.name(), routes.get(driver.id()).legs().stream().map(leg -> new Leg(
                stops.get(leg.destinationId()), leg.driveMillis(), leg.distanceMeters(), leg.coordinates())).toList()))
                .toList();
        RouteResolver routeResolver = (origin, destination) -> {
            var leg = prepared.routing().route(origin, destination.id());
            return new Leg(destination, leg.driveMillis(), leg.distanceMeters(), leg.coordinates());
        };
        return new PreparedScenario(new Scenario(plan.id(), plan.content().name(), depot, assignments),
                routing.routingAttribution(), routeResolver, prepared.dynamicRouting());
    }

    private static void validateAssignments(SavedPlan plan) {
        Set<UUID> drivers = new HashSet<>();
        plan.content().drivers().forEach(driver -> drivers.add(driver.id()));
        Set<UUID> stops = new HashSet<>();
        plan.content().stops().forEach(stop -> stops.add(stop.id()));
        for (DriverRoute route : plan.optimization().result().proposed().routes()) {
            if (!drivers.remove(route.driverId()) || !route.depotId().equals(plan.depotId())
                    || !route.startLocationId().equals(plan.depotId()) || !route.availableAt().equals(Duration.ZERO)) {
                throw invalidAssignments();
            }
            for (UUID id : route.stopIds()) {
                if (!stops.remove(id)) {
                    throw invalidAssignments();
                }
            }
        }
        if (!drivers.isEmpty() || !stops.isEmpty()) {
            throw invalidAssignments();
        }
    }

    private static DispatchFailure invalidAssignments() {
        return new DispatchFailure(DispatchFailure.Kind.INVALID_PLAN,
                "The saved routes do not match this plan. Optimize the plan again in Planner.");
    }

    private static Stop stop(UUID id, String name, PlanAddress location) {
        if (location.latitude() == null || location.provider() == null) {
            throw new DispatchFailure(DispatchFailure.Kind.INVALID_PLAN,
                    "Confirm the depot and all delivery locations in Planner, then optimize the plan again.");
        }
        return new Stop(id, name, new GeoPoint(location.latitude(), location.longitude()));
    }

    public record PlanOption(UUID id, String name) {}

    public record PreparedScenario(Scenario scenario, String attribution, RouteResolver routeResolver,
                                   DynamicRouting dynamicRouting) {}
}
