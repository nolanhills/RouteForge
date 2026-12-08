package com.routeforge.web.controller;

import com.jayway.jsonpath.JsonPath;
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
import com.routeforge.provider.RoutingLocation;
import com.routeforge.provider.SearchArea;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:routeforge-geographic-planning",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
class GeographicPlanningApiTest {
    private static final String SOURCE = "fixture geography";
    private static final String GEOGRAPHY = "/api/geography";
    private static final String PLANS = "/api/plans";
    private static final PlanAddress DEPOT = new PlanAddress("Depot Road", 42.1, -71.1, SOURCE, "depot");
    private static final PlanAddress STOP_A = new PlanAddress("Main Street", 42.2, -71.2, SOURCE, "a");
    private static final PlanAddress STOP_B = new PlanAddress("Elm Street", 42.3, -71.3, SOURCE, "b");
    private static final GeoPoint ROAD_CURVE = new GeoPoint(42.35, -71.24);

    @Autowired
    private MockMvc mvc;

    @Autowired
    private PlanService plans;

    @MockitoBean
    private GeographyProvider provider;

    @BeforeEach
    void configureProvider() {
        when(provider.configured()).thenReturn(true);
        when(provider.name()).thenReturn(SOURCE);
        when(provider.attribution()).thenReturn("Fixture attribution");
        when(provider.search(DEPOT.address(), null)).thenReturn(List.of(addressMatch(DEPOT)));
        when(provider.search(STOP_A.address(), null)).thenReturn(List.of(addressMatch(STOP_A)));
        when(provider.search(STOP_B.address(), null)).thenReturn(List.of(addressMatch(STOP_B)));
        when(provider.matrix(anyList())).thenAnswer(invocation -> matrix(invocation.getArgument(0)));
        when(provider.directions(anyList())).thenAnswer(invocation -> {
            List<GeoPoint> ordered = invocation.getArgument(0);
            return List.of(ordered.getFirst(), ROAD_CURVE, ordered.get(1), ordered.getLast());
        });
    }

    @Test
    void requiresExplicitConfirmationAndExpiresAConsumedCandidate() throws Exception {
        var choice = new PlanAddress("Depot Road, other town", 42.11, -71.12, SOURCE, "alternate");
        when(provider.search("ambiguous", null)).thenReturn(List.of(addressMatch(DEPOT), addressMatch(choice)));
        var results = mvc.perform(get(GEOGRAPHY + "/addresses").param("q", "ambiguous"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[1].location.address").value(choice.address()))
                .andReturn().getResponse().getContentAsString();
        String candidate = JsonPath.read(results, "$[1].candidateId");

        mvc.perform(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(planBody(addressJson(choice))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Look up and confirm this address before saving: " + choice.address()));
        String confirmed = confirm(candidate).andExpect(status().isOk())
                .andExpect(jsonPath("$.providerLocationId").value("alternate"))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(planBody(confirmed)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.depot.latitude").value(42.11));
        confirm(candidate).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("candidate_expired"));
    }

    @Test
    void returnsNearbyBranchesAndSavesTheExplicitlyConfirmedPlace() throws Exception {
        var first = new PlanAddress("Walmart, 1 Harbor Rd", 42.15, -71.1, SOURCE, "harbor");
        var second = new PlanAddress("Walmart, 2 Market Rd", 42.3, -71.1, SOURCE, "market");
        var distant = new PlanAddress("Walmart, 3 Forest Rd", 43.0, -71.1, SOURCE, "forest");
        var matches = List.of(new PlaceMatch(first, "Walmart", "1 Harbor Rd"),
                new PlaceMatch(distant, "Walmart", "3 Forest Rd"),
                new PlaceMatch(second, "Walmart", "2 Market Rd"));
        when(provider.search("Walmart", new SearchArea(point(DEPOT), 25))).thenReturn(matches);
        when(provider.search("Walmart", new SearchArea(point(DEPOT), 5))).thenReturn(matches);

        var results = mvc.perform(get(GEOGRAPHY + "/addresses").param("q", "Walmart")
                        .param("latitude", "42.1").param("longitude", "-71.1").param("radiusMiles", "25"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].name").value("Walmart"))
                .andExpect(jsonPath("$[0].details").value("1 Harbor Rd"))
                .andExpect(jsonPath("$[1].details").value("2 Market Rd"))
                .andExpect(jsonPath("$[1].location.providerLocationId").value("market"))
                .andExpect(jsonPath("$[0].straightLineDistanceMeters").isNumber())
                .andReturn().getResponse().getContentAsString();
        mvc.perform(get(GEOGRAPHY + "/addresses").param("q", "Walmart")
                        .param("latitude", "42.1").param("longitude", "-71.1").param("radiusMiles", "5"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].location.providerLocationId").value("harbor"));

        String candidate = JsonPath.read(results, "$[1].candidateId");
        String depot = searchAndConfirm(DEPOT.address());
        String body = """
                {"name":"Place delivery","depot":%s,"drivers":[{"name":"Dana"}],"stops":[{"location":%s}]}
                """;
        mvc.perform(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(body.formatted(depot, addressJson(second))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Look up and confirm this address before saving: " + second.address()));
        String confirmed = confirm(candidate).andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value(SOURCE))
                .andExpect(jsonPath("$.providerLocationId").value("market"))
                .andExpect(jsonPath("$.longitude").value(second.longitude()))
                .andReturn().getResponse().getContentAsString();
        String plan = mvc.perform(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(body.formatted(depot, confirmed)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mvc.perform(get(PLANS + "/{id}", (String) JsonPath.read(plan, "$.id")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.stops[0].location.providerLocationId").value("market"))
                .andExpect(jsonPath("$.stops[0].location.latitude").value(second.latitude()));
    }

    @Test
    void supportsDepotPlaceNamesAndStreetAddressSearchWithoutARadius() throws Exception {
        when(provider.search("City Hall", null)).thenReturn(List.of(new PlaceMatch(DEPOT, "City Hall", "Depot Road", "place", null)));
        mvc.perform(get(GEOGRAPHY + "/addresses").param("q", "City Hall"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].name").value("City Hall"))
                .andExpect(jsonPath("$[0].kind").value("place"))
                .andExpect(jsonPath("$[0].straightLineDistanceMeters").doesNotExist());

        when(provider.search(STOP_B.address(), new SearchArea(point(DEPOT), 10))).thenReturn(List.of(addressMatch(STOP_B)));
        when(provider.search(STOP_B.address(), new SearchArea(point(DEPOT), null)))
                .thenReturn(List.of(new PlaceMatch(STOP_B, null, null, "address", "approximate")));
        mvc.perform(get(GEOGRAPHY + "/addresses").param("q", STOP_B.address())
                        .param("latitude", "42.1").param("longitude", "-71.1").param("radiusMiles", "10"))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        String matches = mvc.perform(get(GEOGRAPHY + "/addresses").param("q", STOP_B.address())
                        .param("latitude", "42.1").param("longitude", "-71.1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].location.address").value(STOP_B.address()))
                .andExpect(jsonPath("$[0].straightLineDistanceMeters").isNumber())
                .andExpect(jsonPath("$[0].quality").value("approximate"))
                .andReturn().getResponse().getContentAsString();
        confirm(JsonPath.read(matches, "$[0].candidateId")).andExpect(status().isOk())
                .andExpect(jsonPath("$.providerLocationId").value(STOP_B.providerLocationId()))
                .andExpect(jsonPath("$.quality").doesNotHaveJsonPath());
    }

    @Test
    void rejectsInvalidSearchAreasBeforeCallingTheProvider() throws Exception {
        mvc.perform(get(GEOGRAPHY + "/addresses").param("q", "Walmart").param("radiusMiles", "25"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_input"));
        mvc.perform(get(GEOGRAPHY + "/addresses").param("q", "Walmart")
                        .param("latitude", "42.1").param("longitude", "-71.1").param("radiusMiles", "20"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_input"));
        mvc.perform(get(GEOGRAPHY + "/addresses").param("q", "Walmart")
                        .param("latitude", "91").param("longitude", "-71.1").param("radiusMiles", "25"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_input"));
        verifyNoInteractions(provider);
    }

    @Test
    void passesTheOrderedMatrixToJavaAndDrawsOnlyTheProposedNonemptyRoutes() throws Exception {
        String id = createConfirmedPlan();
        var plan = plans.get(UUID.fromString(id));
        var driverA = plan.content().drivers().get(0).id();
        var driverB = plan.content().drivers().get(1).id();
        var stopA = plan.content().stops().get(0).id();
        var stopB = plan.content().stops().get(1).id();

        optimize(id, 0).andExpect(status().isOk())
                .andExpect(jsonPath("$.plan.optimization.matrixSource").value(SOURCE))
                .andExpect(jsonPath("$.plan.optimization.proposed.totalDriveMillis").value(150_000))
                .andExpect(jsonPath("$.plan.optimization.proposed.routes[0].stopIds[0]").value(stopB.toString()))
                .andExpect(jsonPath("$.plan.optimization.proposed.routes[1].stopIds[0]").value(stopA.toString()))
                .andExpect(jsonPath("$.geometry.length()").value(2))
                .andExpect(jsonPath("$.geometry[0].driverId").value(driverA.toString()))
                .andExpect(jsonPath("$.geometry[0].coordinates[1].longitude").value(ROAD_CURVE.longitude()))
                .andExpect(jsonPath("$.geometry[0].coordinates[2].latitude").value(STOP_B.latitude()))
                .andExpect(jsonPath("$.geometry[1].driverId").value(driverB.toString()));

        verify(provider).matrix(List.of(new RoutingLocation(plan.depotId(), point(DEPOT)),
                new RoutingLocation(stopA, point(STOP_A)), new RoutingLocation(stopB, point(STOP_B))));
        verify(provider).directions(List.of(point(DEPOT), point(STOP_B), point(DEPOT)));
        verify(provider).directions(List.of(point(DEPOT), point(STOP_A), point(DEPOT)));
        mvc.perform(get(PLANS + "/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.optimization.proposed.routes[0].stopIds[0]").value(stopB.toString()));
        mvc.perform(get(PLANS + "/{id}/geometry", id).param("routingRevision", "0"))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].driverId").value(driverA.toString()));
        verify(provider, times(1)).matrix(anyList());
        verify(provider, times(2)).directions(List.of(point(DEPOT), point(STOP_B), point(DEPOT)));
    }

    @Test
    void aRoutingEditRejectsBothOldOptimizationAndOldGeometryRequests() throws Exception {
        String id = createConfirmedPlan();
        optimize(id, 0).andExpect(status().isOk());
        var updated = reorderStops(UUID.fromString(id));
        assertEquals(1, updated.routingRevision());
        clearInvocations(provider);

        optimize(id, 0).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale_matrix"));
        mvc.perform(get(PLANS + "/{id}/geometry", id).param("routingRevision", "0"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale_matrix"));
        mvc.perform(get(PLANS + "/{id}/geometry", id).param("routingRevision", "1"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("optimization_missing"));
        verifyNoInteractions(provider);
    }

    @Test
    void anOlderEstimateCannotDrawTheReplacementGeometryForTheSameRevision() throws Exception {
        String id = createConfirmedPlan();
        String first = optimize(id, 0).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String next = optimize(id, 0).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        clearInvocations(provider);

        mvc.perform(get(PLANS + "/{id}/geometry", id).param("routingRevision", "0")
                        .param("calculatedAt", (String) JsonPath.read(first, "$.plan.optimization.calculatedAt")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale_matrix"));
        verifyNoInteractions(provider);
        mvc.perform(get(PLANS + "/{id}/geometry", id).param("routingRevision", "0")
                        .param("calculatedAt", (String) JsonPath.read(next, "$.plan.optimization.calculatedAt")))
                .andExpect(status().isOk());
    }

    @Test
    void refusesToCommitWhenRoutingChangesDuringProviderCalls() throws Exception {
        String id = createConfirmedPlan();
        doAnswer(invocation -> {
            UUID planId = UUID.fromString(id);
            if (plans.get(planId).routingRevision() == 0) {
                reorderStops(planId);
            }
            return invocation.getArgument(0);
        }).when(provider).directions(anyList());

        optimize(id, 0).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale_matrix"));
        mvc.perform(get(PLANS + "/{id}", id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.routingRevision").value(1))
                .andExpect(jsonPath("$.optimization").doesNotExist());
    }

    @Test
    void providerFailureDoesNotOverwriteASavedResult() throws Exception {
        String id = createConfirmedPlan();
        optimize(id, 0).andExpect(status().isOk());
        UUID planId = UUID.fromString(id);
        var saved = plans.get(planId).optimization();
        doThrow(new GeographyException(GeographyException.Kind.TIMEOUT, "Road directions timed out. Try again."))
                .when(provider).directions(anyList());

        optimize(id, 0).andExpect(status().isGatewayTimeout()).andExpect(jsonPath("$.code").value("provider_timeout"));
        assertEquals(saved, plans.get(planId).optimization());
        mvc.perform(get(PLANS + "/{id}/geometry", id).param("routingRevision", "0"))
                .andExpect(status().isGatewayTimeout());
    }

    @Test
    void incompletePlanNoMatchesAndMissingCredentialsReturnUsefulResponses() throws Exception {
        when(provider.search("unmatched", null)).thenReturn(List.of());
        mvc.perform(get(GEOGRAPHY + "/addresses").param("q", "unmatched"))
                .andExpect(status().isOk()).andExpect(content().json("[]"));
        mvc.perform(get(GEOGRAPHY + "/addresses").param("q", " "))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("invalid_input"));
        String legacy = mvc.perform(post(PLANS).contentType(MediaType.APPLICATION_JSON)
                        .content(planBody("{\"address\":\"Unconfirmed depot\"}")))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        optimize(JsonPath.read(legacy, "$.id"), 0).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Look up and confirm the depot before calculating road routes."));
        verify(provider, never()).matrix(anyList());

        when(provider.configured()).thenReturn(false);
        mvc.perform(get(GEOGRAPHY + "/status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false))
                .andExpect(jsonPath("$.attribution").value("Fixture attribution"));
        mvc.perform(get(GEOGRAPHY + "/addresses").param("q", DEPOT.address()))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("provider_not_configured"));
        verify(provider, never()).search(DEPOT.address(), null);
    }

    private String createConfirmedPlan() throws Exception {
        String depot = searchAndConfirm(DEPOT.address());
        String first = searchAndConfirm(STOP_A.address());
        String second = searchAndConfirm(STOP_B.address());
        String body = """
                {"name":"Geographic plan","depot":%s,
                 "drivers":[{"name":"Dana"},{"name":"Drew"},{"name":"Idle"}],
                 "stops":[{"location":%s},{"location":%s}]}
                """.formatted(depot, first, second);
        String response = mvc.perform(post(PLANS).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.id");
    }

    private String searchAndConfirm(String query) throws Exception {
        String matches = mvc.perform(get(GEOGRAPHY + "/addresses").param("q", query)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return confirm(JsonPath.read(matches, "$[0].candidateId")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private ResultActions confirm(String id) throws Exception {
        return mvc.perform(post(GEOGRAPHY + "/confirm").contentType(MediaType.APPLICATION_JSON)
                .content("{\"candidateId\":\"" + id + "\"}"));
    }

    private ResultActions optimize(String id, long revision) throws Exception {
        return mvc.perform(post(PLANS + "/{id}/provider-optimization", id).contentType(MediaType.APPLICATION_JSON)
                .content("{\"routingRevision\":" + revision + "}"));
    }

    private SavedPlan reorderStops(UUID id) {
        var current = plans.get(id).content();
        return plans.update(id, new PlanContent(current.name(), current.depot(), current.drivers(), current.stops().reversed()));
    }

    private static String planBody(String depot) {
        return """
                {"name":"Address confirmation","depot":%s,"drivers":[{"name":"Dana"}],
                 "stops":[{"location":{"address":"Pending address"}}]}
                """.formatted(depot);
    }

    private static String addressJson(PlanAddress address) {
        return """
                {"address":"%s","latitude":%s,"longitude":%s,"provider":"%s","providerLocationId":"%s"}
                """.formatted(address.address(), address.latitude(), address.longitude(), address.provider(),
                address.providerLocationId());
    }

    private static PlaceMatch addressMatch(PlanAddress address) {
        return new PlaceMatch(address, null, null);
    }

    private static GeoPoint point(PlanAddress address) {
        return new GeoPoint(address.latitude(), address.longitude());
    }

    private static TravelMatrix matrix(List<RoutingLocation> locations) {
        int[][] seconds = {{0, 10, 40}, {20, 0, 400}, {80, 500, 0}};
        TravelCost[][] costs = new TravelCost[seconds.length][seconds.length];
        for (int origin = 0; origin < seconds.length; origin++) {
            for (int destination = 0; destination < seconds.length; destination++) {
                int value = seconds[origin][destination];
                costs[origin][destination] = new TravelCost(Duration.ofSeconds(value), value * 10L);
            }
        }
        return new TravelMatrix(locations.stream().map(RoutingLocation::id).toList(), costs);
    }
}
