package com.routeforge.application.dispatch;

import com.jayway.jsonpath.JsonPath;
import com.routeforge.application.planning.AddressConfirmationService;
import com.routeforge.application.planning.PlanService;
import com.routeforge.application.planning.SavedPlan;
import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.GeographyException;
import com.routeforge.provider.GeographyProvider;
import com.routeforge.provider.GeographyProvider.PlaceMatch;
import com.routeforge.provider.GeographyProvider.RoadLeg;
import com.routeforge.provider.RoutingLocation;
import com.routeforge.web.controller.DispatchController;
import com.routeforge.web.error.PlanErrorHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:routeforge-dispatch",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
class DispatchApiTest {
    private static final String ROOT = "/api/dispatch";
    private static final String SIMULATIONS = ROOT + "/simulations";
    private static final String SOURCE = "fixture geography";
    private static final PlanAddress DEPOT = new PlanAddress("Depot Road", 40.4, -80.0, SOURCE, "depot");
    private static final PlanAddress DELIVERY = new PlanAddress("Market Street", 40.42, -79.98, SOURCE, "delivery");
    private static final GeoPoint CURVE = new GeoPoint(40.42, -80.0);
    private static final AtomicLong NANOS = new AtomicLong();

    @Autowired private MockMvc mvc;
    @Autowired private PlanService plans;
    @Autowired private AddressConfirmationService addresses;
    @Autowired private DispatchScenarios scenarios;
    @MockitoBean private GeographyProvider provider;
    @TestBean(methodName = "testSessions") private DispatchSessions dispatchSessions;

    static DispatchSessions testSessions() {
        return new DispatchSessions(NANOS::get);
    }

    @BeforeEach
    void configureProvider() {
        when(provider.configured()).thenReturn(true);
        when(provider.name()).thenReturn(SOURCE);
        when(provider.attribution()).thenReturn("Fixture attribution");
        for (PlanAddress address : List.of(DEPOT, DELIVERY)) {
            when(provider.search(address.address(), null)).thenReturn(List.of(new PlaceMatch(address, null, null)));
        }
        when(provider.routeLegs(anyList())).thenAnswer(invocation -> {
            List<GeoPoint> points = invocation.getArgument(0);
            TravelCost legCost = new TravelCost(Duration.ofMinutes(1), 2_000);
            if (points.size() == 2) {
                return List.of(new RoadLeg(legCost, List.of(points.getFirst(), CURVE, points.getLast())));
            }
            return List.of(new RoadLeg(legCost, List.of(points.getFirst(), CURVE, points.get(1))),
                    new RoadLeg(legCost, List.of(points.get(1), CURVE, points.getLast())));
        });
    }

    @Test
    void runsACompleteShiftWithoutWritingThePlanOrMakingRoutingCallsDuringTheShift() throws Exception {
        SavedPlan plan = optimizedPlan(confirmedPlan());
        mvc.perform(get("/dispatch")).andExpect(status().isOk()).andExpect(view().name("dispatch"));
        mvc.perform(get(ROOT + "/plans")).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].id", hasItem(plan.id().toString())));
        String simulation = open(plan.id()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.attribution").value("Fixture attribution"))
                .andExpect(jsonPath("$.snapshot.status").value("READY"))
                .andExpect(jsonPath("$.scenario.assignments[0].legs[0].coordinates[1].longitude").value(CURVE.longitude()))
                .andExpect(jsonPath("$.scenario.assignments[1].legs").isEmpty())
                .andReturn().getResponse().getHeader("Location");
        verify(provider, times(1)).routeLegs(anyList());
        clearInvocations(provider);

        configureIncidents(simulation, "INCIDENT_FREE", "42").andExpect(status().isOk());
        command(simulation, "START").andExpect(status().isOk())
                .andExpect(jsonPath("$.drivers[0].state").value("EN_ROUTE"))
                .andExpect(jsonPath("$.drivers[1].state").value("FINISHED"));
        advanceMillis(20_000);
        command(simulation, "START").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("invalid_simulation_command"));
        command(simulation, "PAUSE").andExpect(status().isOk())
                .andExpect(jsonPath("$.elapsedMillis").value(20_000));
        advanceMillis(9_000);
        command(simulation, "SET_SPEED", 5).andExpect(status().isOk())
                .andExpect(jsonPath("$.elapsedMillis").value(20_000));
        command(simulation, "RESUME").andExpect(status().isOk())
                .andExpect(jsonPath("$.speed").value(5));
        advanceMillis(8_000);
        mvc.perform(get(simulation)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.drivers[0].state").value("SERVICING"))
                .andExpect(jsonPath("$.completedStops").value(0));
        advanceMillis(35_999);
        mvc.perform(get(simulation)).andExpect(jsonPath("$.elapsedMillis").value(239_995))
                .andExpect(jsonPath("$.completedStops").value(0));
        advanceMillis(1);
        mvc.perform(get(simulation)).andExpect(jsonPath("$.elapsedMillis").value(240_000))
                .andExpect(jsonPath("$.completedStops").value(1))
                .andExpect(jsonPath("$.drivers[0].destination.id").value(plan.depotId().toString()));
        advanceMillis(12_000);
        mvc.perform(get(simulation)).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.summary.elapsedMillis").value(300_000))
                .andExpect(jsonPath("$.summary.totalServiceMillis").value(180_000))
                .andExpect(jsonPath("$.summary.totalDriveMillis").value(120_000))
                .andExpect(jsonPath("$.summary.totalDistanceMeters").value(4_000))
                .andExpect(jsonPath("$.summary.outcome").value("COMPLETE"));
        command(simulation, "RESET").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.elapsedMillis").value(0))
                .andExpect(jsonPath("$.completedStops").value(0))
                .andExpect(jsonPath("$.events").isEmpty());
        mvc.perform(delete(simulation)).andExpect(status().isNoContent());
        mvc.perform(get(simulation)).andExpect(status().isNotFound());

        verifyNoInteractions(provider);
        assertEquals(plan, plans.get(plan.id()));
    }

    @Test
    void configuresIncidentsBeforeDepartureAndKeepsSeedAndPresetOnReset() throws Exception {
        var opened = open(optimizedPlan(confirmedPlan()).id()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.snapshot.preset").value("REALISTIC"))
                .andExpect(jsonPath("$.snapshot.seed").isString())
                .andExpect(jsonPath("$.snapshot.developmentIncidentsEnabled").value(false))
                .andExpect(jsonPath("$.snapshot.incidents").isEmpty())
                .andReturn().getResponse();
        String simulation = opened.getHeader("Location");
        Long.parseLong(JsonPath.read(opened.getContentAsString(), "$.snapshot.seed"));

        configureIncidents(simulation, "UNKNOWN", "1").andExpect(status().isBadRequest());
        configureIncidents(simulation, "REALISTIC", "9223372036854775808")
                .andExpect(status().isBadRequest());
        sendCommand(simulation, """
                {"command":"CONFIGURE_INCIDENTS","preset":"INCIDENT_FREE","seed":"41","forcedIncident":"SICK_DRIVER"}
                """).andExpect(status().isBadRequest());
        String seed = Long.toString(Long.MIN_VALUE);
        configureIncidents(simulation, "INCIDENT_FREE", seed).andExpect(status().isOk())
                .andExpect(jsonPath("$.preset").value("INCIDENT_FREE"))
                .andExpect(jsonPath("$.seed").value(seed));

        command(simulation, "START").andExpect(status().isOk());
        configureIncidents(simulation, "CHALLENGING", "43").andExpect(status().isConflict());
        command(simulation, "PAUSE").andExpect(status().isOk());
        command(simulation, "NEW_SEED").andExpect(status().isConflict());
        command(simulation, "RESUME").andExpect(status().isOk());
        advanceMillis(300_000);
        mvc.perform(get(simulation)).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.summary.seed").value(seed));
        configureIncidents(simulation, "CHALLENGING", "43").andExpect(status().isConflict());
        command(simulation, "RESET").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.preset").value("INCIDENT_FREE"))
                .andExpect(jsonPath("$.seed").value(seed))
                .andExpect(jsonPath("$.incidents").isEmpty());

        var regenerated = command(simulation, "NEW_SEED").andExpect(status().isOk())
                .andExpect(jsonPath("$.preset").value("INCIDENT_FREE"))
                .andExpect(jsonPath("$.seed").isString())
                .andReturn().getResponse();
        String newSeed = JsonPath.read(regenerated.getContentAsString(), "$.seed");
        Long.parseLong(newSeed);
        assertNotEquals(seed, newSeed);
        configureIncidents(simulation, "STRESS_TEST", newSeed).andExpect(status().isOk())
                .andExpect(jsonPath("$.preset").value("STRESS_TEST"))
                .andExpect(jsonPath("$.seed").value(newSeed));
        mvc.perform(delete(simulation)).andExpect(status().isNoContent());
    }

    @Test
    void exposesOnlyOccurredIncidentsAndReplaysTheSameBreakdownAcrossRequests() throws Exception {
        enableDevelopmentIncidents();
        SavedPlan plan = optimizedPlan(confirmedPlan());
        String simulation = open(plan.id()).andExpect(status().isCreated())
                .andExpect(jsonPath("$.snapshot.developmentIncidentsEnabled").value(true))
                .andReturn().getResponse().getHeader("Location");
        clearInvocations(provider);

        sendCommand(simulation, """
                {"command":"CONFIGURE_INCIDENTS","preset":"INCIDENT_FREE","seed":"123","forcedIncident":"VEHICLE_BREAKDOWN"}
                """).andExpect(status().isOk())
                .andExpect(jsonPath("$.incidents").isEmpty());
        var started = command(simulation, "START").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        advanceMillis(300_000);
        var interruption = mvc.perform(get(simulation)).andExpect(status().isOk())
                .andExpect(jsonPath("$.drivers[0].state").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.drivers[0].estimatedCompletionMillis").isEmpty())
                .andExpect(jsonPath("$.drivers[0].finishedAtMillis").isEmpty())
                .andExpect(jsonPath("$.incidents[0].type").value("VEHICLE_BREAKDOWN"))
                .andExpect(jsonPath("$.incidents[0].status").value("REQUIRES_INTERVENTION"))
                .andExpect(jsonPath("$.incidents[0].recoveryAtMillis").isEmpty())
                .andReturn().getResponse().getContentAsString();
        Number occurredAt = JsonPath.read(interruption, "$.incidents[0].occurredAtMillis");
        int undelivered = occurredAt.longValue() < 60_000 ? 1 : 0;
        String first = shiftResultAfterBreakdown(simulation, interruption, undelivered);
        var result = JsonPath.parse(first);
        assertEquals("INCOMPLETE", result.read("$.summary.outcome", String.class));
        assertEquals(0, result.read("$.summary.driversReturned", Integer.class));
        assertEquals(1, result.read("$.summary.unavailableDrivers", Integer.class));
        assertEquals(1, result.read("$.summary.incidentsByType.VEHICLE_BREAKDOWN", Integer.class));
        assertNull(result.read("$.summary.completionDifferenceMillis"));
        assertEquals(undelivered, result.read("$.summary.undeliveredStops", Integer.class));
        assertEquals(1 - undelivered, result.read("$.summary.completedStops", Integer.class));
        assertEquals(undelivered == 1 ? List.of(plan.content().stops().getFirst().id().toString()) : List.of(),
                result.read("$.drivers[0].remainingStopIds", List.class));
        assertEquals(occurredAt.longValue() == 0 ? 1 : 0,
                JsonPath.parse(started).read("$.incidents", List.class).size());

        command(simulation, "RESET").andExpect(status().isOk())
                .andExpect(jsonPath("$.incidents").isEmpty())
                .andExpect(jsonPath("$.forcedIncident").value("VEHICLE_BREAKDOWN"))
                .andExpect(jsonPath("$.seed").value("123"));
        command(simulation, "SET_SPEED", 60).andExpect(status().isOk());
        command(simulation, "START").andExpect(status().isOk());
        for (int tick = 0; tick < 5; tick++) {
            advanceMillis(1_000);
            mvc.perform(get(simulation)).andExpect(status().isOk());
        }
        var replay = mvc.perform(get(simulation)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        replay = shiftResultAfterBreakdown(simulation, replay, undelivered);
        for (String field : List.of("$.drivers", "$.incidents", "$.summary", "$.elapsedMillis")) {
            assertEquals(JsonPath.parse(first).read(field, Object.class), JsonPath.parse(replay).read(field, Object.class));
        }
        mvc.perform(delete(simulation)).andExpect(status().isNoContent());
        verifyNoInteractions(provider);
        assertEquals(plan, plans.get(plan.id()));
    }

    @Test
    void freezesTheClockForPreviewsAndConfirmsOnceWithoutRepeatingRouting() throws Exception {
        SavedPlan plan = optimizedPlan(confirmedPlan());
        String simulation = open(plan.id()).andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");
        UUID source = plan.content().drivers().getFirst().id();
        UUID receiver = plan.content().drivers().getLast().id();
        UUID stop = plan.content().stops().getFirst().id();
        configureIncidents(simulation, "INCIDENT_FREE", "101").andExpect(status().isOk());
        command(simulation, "START").andExpect(status().isOk());
        advanceMillis(20_000);
        var paused = JsonPath.parse(body(command(simulation, "PAUSE").andExpect(status().isOk())));
        long revision = paused.read("$.revision", Long.class);
        String transfer = transfer(revision, source, receiver, stop);
        clearInvocations(provider);

        advanceMillis(90_000);
        doThrow(new GeographyException(GeographyException.Kind.TIMEOUT, "The provider did not respond."))
                .when(provider).routeLegs(anyList());
        intervention(simulation, "preview", transfer).andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("provider_timeout"));
        assertEquals(paused.jsonString(), JsonPath.parse(body(mvc.perform(get(simulation)))).jsonString());

        TravelCost cost = new TravelCost(Duration.ofSeconds(90), 3_000);
        doAnswer(invocation -> {
            List<GeoPoint> points = invocation.getArgument(0);
            assertEquals(2, points.size());
            assertEquals(paused.read("$.drivers[0].position.latitude", Double.class), points.getFirst().latitude());
            assertEquals(paused.read("$.drivers[0].position.longitude", Double.class), points.getFirst().longitude());
            assertEquals(new GeoPoint(DEPOT.latitude(), DEPOT.longitude()), points.getLast());
            return List.of(new RoadLeg(cost, points));
        }).when(provider).routeLegs(anyList());
        String canceledPreview = previewId(intervention(simulation, "preview", transfer).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")));
        assertEquals(paused.jsonString(), JsonPath.parse(body(mvc.perform(get(simulation)))).jsonString());
        String canceled = decision(canceledPreview, revision);
        var afterCancel = JsonPath.parse(body(intervention(simulation, "cancel", canceled)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAUSED"))));
        intervention(simulation, "confirm", canceled).andExpect(status().isConflict());
        assertEquals(paused.read("$.drivers", Object.class), afterCancel.read("$.drivers", Object.class));
        assertEquals(paused.read("$.events", Object.class), afterCancel.read("$.events", Object.class));

        revision = afterCancel.read("$.revision", Long.class);
        String currentPreview = previewId(intervention(simulation, "preview", transfer(revision, source, receiver, stop))
                .andExpect(status().isOk()));
        clearInvocations(provider);
        intervention(simulation, "confirm", decision(currentPreview, revision - 1)).andExpect(status().isConflict());
        String confirmed = decision(currentPreview, revision);
        intervention(simulation, "confirm", confirmed).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED"))
                .andExpect(jsonPath("$.elapsedMillis").value(20_000))
                .andExpect(jsonPath("$.drivers[0].remainingStopIds").isEmpty())
                .andExpect(jsonPath("$.drivers[1].remainingStopIds[0]").value(stop.toString()));
        intervention(simulation, "confirm", confirmed).andExpect(status().isConflict());
        command(simulation, "RESUME").andExpect(status().isOk());
        advanceMillis(500_000);
        mvc.perform(get(simulation)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.completedStops").value(1))
                .andExpect(jsonPath("$.drivers[1].completedStopIds[0]").value(stop.toString()));
        verifyNoInteractions(provider);
        assertEquals(plan, plans.get(plan.id()));
        mvc.perform(delete(simulation)).andExpect(status().isNoContent());
    }

    @Test
    void acknowledgesAndRecoversAnUnavailableDriverWithoutRestoringTheVehicle() throws Exception {
        enableDevelopmentIncidents();
        SavedPlan plan = optimizedPlan(confirmedPlan());
        String simulation = open(plan.id()).andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");
        UUID source = plan.content().drivers().getFirst().id();
        UUID receiver = plan.content().drivers().getLast().id();
        UUID stop = plan.content().stops().getFirst().id();
        sendCommand(simulation, """
                {"command":"CONFIGURE_INCIDENTS","preset":"INCIDENT_FREE","seed":"11",
                 "forcedIncident":"SICK_DRIVER","forcedIncidentDriverId":"%s"}
                """.formatted(source)).andExpect(status().isOk())
                .andExpect(jsonPath("$.forcedIncidentDriverId").value(source.toString()));
        long current = revision(command(simulation, "START").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INTERVENTION_REQUIRED"))
                .andExpect(jsonPath("$.drivers[0].state").value("UNAVAILABLE")));
        clearInvocations(provider);
        String acknowledgement = """
                {"command":"ACKNOWLEDGE_INCIDENT","revision":%d,"incidentId":1}
                """.formatted(current);
        current = revision(sendCommand(simulation, acknowledgement).andExpect(status().isOk())
                .andExpect(jsonPath("$.drivers[0].state").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.incidents[0].status").value("REQUIRES_INTERVENTION"))
                .andExpect(jsonPath("$.incidents[0].acknowledgedAtMillis").value(0)));
        sendCommand(simulation, acknowledgement).andExpect(status().isConflict());

        String preview = previewId(intervention(simulation, "preview", transfer(current, source, receiver, stop))
                .andExpect(status().isOk()));
        intervention(simulation, "confirm", decision(preview, current)).andExpect(status().isOk())
                .andExpect(jsonPath("$.elapsedMillis").value(0))
                .andExpect(jsonPath("$.drivers[0].state").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.drivers[1].remainingStopIds[0]").value(stop.toString()));
        command(simulation, "RESUME").andExpect(status().isOk());
        advanceMillis(300_000);
        mvc.perform(get(simulation)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.completedStops").value(1))
                .andExpect(jsonPath("$.summary.driversReturned").value(1))
                .andExpect(jsonPath("$.summary.unavailableDrivers").value(1))
                .andExpect(jsonPath("$.summary.deliveryOutcome").value("COMPLETE"))
                .andExpect(jsonPath("$.summary.fleetOutcome").value("INCOMPLETE"))
                .andExpect(jsonPath("$.summary.undeliveredStops").value(0));
        verifyNoInteractions(provider);
        mvc.perform(delete(simulation)).andExpect(status().isNoContent());
    }

    @Test
    void approvesOnlyTheCurrentOptimizationAndReportsRecoveryWithoutChangingTheSavedPlan() throws Exception {
        enableDevelopmentIncidents();
        SavedPlan plan = optimizedPlan(confirmedPlan());
        String simulation = open(plan.id()).andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");
        UUID source = plan.content().drivers().getFirst().id();
        UUID receiver = plan.content().drivers().getLast().id();
        UUID stop = plan.content().stops().getFirst().id();
        sendCommand(simulation, """
                {"command":"CONFIGURE_INCIDENTS","preset":"INCIDENT_FREE","seed":"11",
                 "forcedIncident":"SICK_DRIVER","forcedIncidentDriverId":"%s"}
                """.formatted(source)).andExpect(status().isOk());
        long current = revision(command(simulation, "START").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("INTERVENTION_REQUIRED")));
        String request = """
                {"mode":"RECOVER_OUTSTANDING","revision":%d}
                """.formatted(current);

        when(provider.dispatchCosts(anyList(), anyList())).thenThrow(new GeographyException(
                GeographyException.Kind.TIMEOUT, "Fixture matrix timed out."));
        intervention(simulation, "optimization", request).andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.code").value("provider_timeout"));
        mvc.perform(get(simulation)).andExpect(jsonPath("$.deliveries[0].driverId").value(source.toString()))
                .andExpect(jsonPath("$.elapsedMillis").value(0));

        doAnswer(call -> {
            List<RoutingLocation> origins = call.getArgument(0);
            List<RoutingLocation> destinations = call.getArgument(1);
            TravelCost[][] costs = new TravelCost[origins.size()][destinations.size()];
            for (TravelCost[] row : costs) java.util.Arrays.fill(row, new TravelCost(Duration.ofMinutes(1), 2_000));
            return costs;
        }).when(provider).dispatchCosts(anyList(), anyList());
        String canceled = previewId(intervention(simulation, "optimization", request).andExpect(status().isOk())
                .andExpect(jsonPath("$.baseline.coveredDeliveries").value(0))
                .andExpect(jsonPath("$.proposed.coveredDeliveries").value(1))
                .andExpect(jsonPath("$.recoveredDeliveryIds[0]").value(stop.toString())));
        mvc.perform(get(simulation)).andExpect(jsonPath("$.pendingPreviewId").value(canceled))
                .andExpect(jsonPath("$.deliveries[0].driverId").value(source.toString()));
        intervention(simulation, "cancel", decision(canceled, current)).andExpect(status().isOk());
        intervention(simulation, "confirm", decision(canceled, current)).andExpect(status().isConflict());

        String expired = previewId(intervention(simulation, "optimization", request).andExpect(status().isOk()));
        advanceMillis(Duration.ofMinutes(5).toMillis());
        intervention(simulation, "confirm", decision(expired, current)).andExpect(status().isConflict());

        String superseded = previewId(intervention(simulation, "optimization", request).andExpect(status().isOk()));
        String approved = previewId(intervention(simulation, "optimization", request).andExpect(status().isOk()));
        intervention(simulation, "confirm", decision(superseded, current)).andExpect(status().isConflict());
        clearInvocations(provider);
        intervention(simulation, "confirm", decision(approved, current)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED"))
                .andExpect(jsonPath("$.elapsedMillis").value(0))
                .andExpect(jsonPath("$.deliveries[0].driverId").value(receiver.toString()))
                .andExpect(jsonPath("$.events[?(@.type == 'OPTIMIZATION_APPROVED')].optimization.mode",
                        hasItem("RECOVER_OUTSTANDING")));
        intervention(simulation, "confirm", decision(approved, current)).andExpect(status().isConflict());
        command(simulation, "RESUME").andExpect(status().isOk());
        advanceMillis(300_000);
        mvc.perform(get(simulation)).andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.optimizationCount").value(1))
                .andExpect(jsonPath("$.summary.interventionCount").value(0))
                .andExpect(jsonPath("$.summary.uniqueRecoveredDeliveries").value(1))
                .andExpect(jsonPath("$.summary.optimizations[0].improvements").isEmpty())
                .andExpect(jsonPath("$.summary.deliveryOutcome").value("COMPLETE"))
                .andExpect(jsonPath("$.summary.fleetOutcome").value("INCOMPLETE"));
        verifyNoInteractions(provider);
        assertEquals(plan, plans.get(plan.id()));
        advanceMillis(Duration.ofMinutes(30).toMillis());
        intervention(simulation, "optimization", request).andExpect(status().isNotFound());
    }

    @Test
    void checksRevisionAfterRoutingWithoutBlockingShiftCommands() throws Exception {
        enableDevelopmentIncidents();
        SavedPlan plan = optimizedPlan(confirmedPlan());
        String simulation = open(plan.id()).andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        sendCommand(simulation, """
                {"command":"CONFIGURE_INCIDENTS","preset":"INCIDENT_FREE","seed":"11","forcedIncident":"SICK_DRIVER"}
                """).andExpect(status().isOk());
        long current = revision(command(simulation, "START").andExpect(status().isOk()));
        var matrixStarted = new CountDownLatch(1);
        var releaseMatrix = new CountDownLatch(1);
        when(provider.dispatchCosts(anyList(), anyList())).thenAnswer(call -> {
            matrixStarted.countDown();
            assertTrue(releaseMatrix.await(10, TimeUnit.SECONDS));
            List<RoutingLocation> origins = call.getArgument(0);
            List<RoutingLocation> destinations = call.getArgument(1);
            TravelCost[][] costs = new TravelCost[origins.size()][destinations.size()];
            for (TravelCost[] row : costs) java.util.Arrays.fill(row, new TravelCost(Duration.ofMinutes(1), 2_000));
            return costs;
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var optimization = executor.submit(() -> intervention(simulation, "optimization", """
                    {"mode":"RECOVER_OUTSTANDING","revision":%d}
                    """.formatted(current)).andReturn().getResponse().getStatus());
            try {
                assertTrue(matrixStarted.await(5, TimeUnit.SECONDS));
                var acknowledgement = executor.submit(() -> sendCommand(simulation, """
                        {"command":"ACKNOWLEDGE_INCIDENT","revision":%d,"incidentId":1}
                        """.formatted(current)).andReturn().getResponse().getStatus());
                assertEquals(200, acknowledgement.get(5, TimeUnit.SECONDS));
            } finally {
                releaseMatrix.countDown();
            }
            assertEquals(409, optimization.get(5, TimeUnit.SECONDS));
        }
        mvc.perform(get(simulation)).andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingPreviewId").isEmpty())
                .andExpect(jsonPath("$.drivers[0].state").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.elapsedMillis").value(0));
        mvc.perform(delete(simulation)).andExpect(status().isNoContent());
    }

    private String shiftResultAfterBreakdown(String simulation, String interruption, int undelivered) throws Exception {
        if (undelivered == 0) {
            assertEquals("COMPLETED", JsonPath.read(interruption, "$.status"));
            return interruption;
        }
        assertEquals("INTERVENTION_REQUIRED", JsonPath.read(interruption, "$.status"));
        long revision = JsonPath.parse(interruption).read("$.revision", Long.class);
        return body(sendCommand(simulation, """
                {"command":"END_SHIFT","revision":%d}
                """.formatted(revision)).andExpect(status().isOk()));
    }

    private void enableDevelopmentIncidents() {
        mvc = MockMvcBuilders.standaloneSetup(new DispatchController(scenarios, new DispatchSessions(NANOS::get, true)))
                .setControllerAdvice(new PlanErrorHandler()).build();
    }

    @Test
    void rejectsUnoptimizedPlansAndUnavailableRoadDataBeforeStarting() throws Exception {
        SavedPlan plan = confirmedPlan();
        mvc.perform(get(ROOT + "/plans")).andExpect(jsonPath("$[*].id", not(hasItem(plan.id().toString()))));
        open(plan.id()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("optimization_missing"));
        optimizedPlan(plan);
        when(provider.configured()).thenReturn(false);
        open(plan.id()).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("provider_not_configured"));
        when(provider.configured()).thenReturn(true);
        doReturn(List.of()).when(provider).routeLegs(anyList());
        open(plan.id()).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("provider_invalid_response"));
    }

    @Test
    void rejectsInvalidCommandsAndExpiresAbandonedSimulations() throws Exception {
        String simulation = open(optimizedPlan(confirmedPlan()).id()).andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");
        command(simulation, "PAUSE").andExpect(status().isConflict());
        command(simulation, "STOP_EVERYTHING").andExpect(status().isBadRequest());
        command(simulation, "SET_SPEED").andExpect(status().isBadRequest());
        command(simulation, "SET_SPEED", 20).andExpect(status().isBadRequest());
        command(simulation, "START", 5).andExpect(status().isBadRequest());
        command(simulation, "START").andExpect(status().isOk());
        advanceMillis(Duration.ofMinutes(30).toMillis());
        mvc.perform(get(simulation)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("simulation_not_found"));
        intervention(simulation, "preview", """
                {"action":"REMOVE_DRIVER","revision":0}
                """).andExpect(status().isNotFound());
        intervention(simulation, "confirm", decision(UUID.randomUUID().toString(), 0))
                .andExpect(status().isNotFound());
        intervention(SIMULATIONS + "/not-a-uuid", "cancel", decision(UUID.randomUUID().toString(), 0))
                .andExpect(status().isBadRequest());
    }

    private SavedPlan confirmedPlan() {
        return plans.create(new PlanContent("Pittsburgh lunch deliveries", confirm(DEPOT),
                List.of(new PlanContent.Driver(null, "Alex"), new PlanContent.Driver(null, "Jordan")),
                List.of(new PlanContent.Stop(null, confirm(DELIVERY), "Market lunch"))));
    }

    private PlanAddress confirm(PlanAddress address) {
        return addresses.confirm(addresses.search(address.address(), null).getFirst().candidateId());
    }

    private SavedPlan optimizedPlan(SavedPlan plan) {
        TravelCost legCost = new TravelCost(Duration.ofMinutes(1), 2_000);
        TravelCost zero = new TravelCost(Duration.ZERO, 0);
        TravelMatrix matrix = new TravelMatrix(List.of(plan.depotId(), plan.content().stops().getFirst().id()),
                new TravelCost[][]{{zero, legCost}, {legCost, zero}});
        return plans.optimize(plan.id(), plan.routingRevision(), matrix, SOURCE, null);
    }

    private ResultActions open(UUID planId) throws Exception {
        return mvc.perform(post(SIMULATIONS).contentType(MediaType.APPLICATION_JSON)
                .content("{\"planId\":\"" + planId + "\"}"));
    }

    private ResultActions command(String simulation, String command) throws Exception {
        return command(simulation, command, null);
    }

    private ResultActions command(String simulation, String command, Integer speed) throws Exception {
        return sendCommand(simulation, "{\"command\":\"" + command + "\",\"speed\":" + speed + "}");
    }

    private ResultActions configureIncidents(String simulation, String preset, String seed) throws Exception {
        return sendCommand(simulation, """
                {"command":"CONFIGURE_INCIDENTS","preset":"%s","seed":"%s"}
                """.formatted(preset, seed));
    }

    private ResultActions sendCommand(String simulation, String body) throws Exception {
        return mvc.perform(post(simulation + "/commands").contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions intervention(String simulation, String operation, String body) throws Exception {
        return mvc.perform(post(simulation + "/interventions/" + operation).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static String transfer(long revision, UUID source, UUID receiver, UUID stop) {
        return """
                {"action":"REASSIGN","revision":%d,"sourceDriverId":"%s","receivingDriverId":"%s","deliveryIds":["%s"]}
                """.formatted(revision, source, receiver, stop);
    }

    private static String decision(String preview, long revision) {
        return """
                {"previewId":"%s","revision":%d}
                """.formatted(preview, revision);
    }

    private static long revision(ResultActions result) throws Exception {
        return JsonPath.parse(body(result)).read("$.revision", Long.class);
    }

    private static String previewId(ResultActions result) throws Exception {
        return JsonPath.read(body(result), "$.id");
    }

    private static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString();
    }

    private static void advanceMillis(long elapsed) {
        NANOS.addAndGet(Duration.ofMillis(elapsed).toNanos());
    }
}
