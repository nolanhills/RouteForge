package com.routeforge.provider.openrouteservice;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.GeographyException;
import com.routeforge.provider.GeographyException.Kind;
import com.routeforge.provider.RoutingLocation;
import com.routeforge.provider.SearchArea;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.queryParam;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.web.util.UriUtils.encode;

class OpenRouteServiceProviderTest {
    private static final String BASE_URL = "https://provider.example";
    private static final String MATRIX_URL = BASE_URL + "/openrouteservice/v2/matrix/driving-car";
    private static final String DIRECTIONS_URL = BASE_URL + "/openrouteservice/v2/directions/driving-car/geojson";
    private static final String API_KEY = "private-test-key";
    private static final MediaType GEO_JSON = MediaType.parseMediaType("application/geo+json");
    private static final RoutingLocation DEPOT = new RoutingLocation(new UUID(0, 1), new GeoPoint(42.36, -71.08));
    private static final RoutingLocation STOP = new RoutingLocation(new UUID(0, 2), new GeoPoint(42.38, -71.02));

    private MockRestServiceServer server;
    private RestClient client;
    private OpenRouteServiceProvider provider;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(builder).build();
        client = builder.build();
        provider = new OpenRouteServiceProvider(client, API_KEY);
    }

    @Test
    void encodesNamesAndDoesNotAcceptAddressOrLocalityFallbacksForPlaceSearch() {
        server.expect(request -> {
                    assertEquals("/pelias/v1/search", request.getURI().getPath());
                    assertTrue(request.getURI().getRawQuery().contains("text=A%20%26%20B%20%2B%20Caf%C3%A9"));
                    assertFalse(request.getURI().toString().contains(API_KEY));
                }).andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, API_KEY))
                .andRespond(withSuccess("""
                        {"features":[
                          {"geometry":{"type":"Point","coordinates":[-71.08,42.36]},
                           "properties":{"gid":"osm:venue:1","name":"A & B + Café","label":"A & B + Café, Boston","layer":"venue"}},
                          {"geometry":{"type":"Point","coordinates":[-71.07,42.35]},
                           "properties":{"gid":"osm:locality:2","label":"Boston","layer":"locality"}},
                          {"geometry":{"type":"Point","coordinates":[-71.02,42.38]},
                           "properties":{"gid":"osm:address:3","label":"10 Café Street, Boston","layer":"address"}}
                        ]}
                        """, GEO_JSON));

        assertEquals(List.of(new PlanAddress("A & B + Café, Boston", 42.36, -71.08, "openrouteservice", "osm:venue:1")),
                provider.search("A & B + Café"));
        server.verify();
    }

    @ParameterizedTest
    @CsvSource({"5,8.04672", "10,16.09344", "25,40.2336", "50,80.4672"})
    void focusesAndBoundsSearchAtTheDepotWithRadiusInKilometers(int miles, String kilometers) {
        expectGeocode().andExpect(queryParam("text", "Walmart"))
                .andExpect(queryParam("layers", "venue"))
                .andExpect(queryParam("focus.point.lat", "42.36"))
                .andExpect(queryParam("focus.point.lon", "-71.08"))
                .andExpect(queryParam("boundary.circle.lat", "42.36"))
                .andExpect(queryParam("boundary.circle.lon", "-71.08"))
                .andExpect(queryParam("boundary.circle.radius", kilometers))
                .andRespond(withSuccess("{\"features\":[]}", GEO_JSON));

        assertEquals(List.of(), provider.search("Walmart", new SearchArea(DEPOT.point(), miles)));
        server.verify();
    }

    @Test
    void returnsSeparateSameNameBranchesWithTheirStreetDetailsAndProviderIds() {
        expectGeocode().andRespond(withSuccess("""
                {"features":[
                  {"geometry":{"type":"Point","coordinates":[-71.07,42.36]},
                   "properties":{"gid":"osm:venue:1","name":"Walmart","label":"Walmart, Boston, MA, USA",
                   "layer":"venue","housenumber":"20","street":"Main Street"}},
                  {"geometry":{"type":"Point","coordinates":[-71.02,42.38]},
                   "properties":{"gid":"osm:venue:2","name":"Walmart","label":"Walmart, Boston, MA, USA",
                   "layer":"venue","housenumber":"55","street":"School Street"}},
                  {"geometry":{"type":"Point","coordinates":[-71.07,42.36]},
                   "properties":{"gid":"osm:venue:1","name":"Walmart","label":"Walmart, Boston, MA, USA",
                   "layer":"venue","housenumber":"20","street":"Main Street"}}
                ]}
                """, GEO_JSON));

        var matches = provider.search("Walmart", new SearchArea(DEPOT.point(), 25));
        assertEquals(2, matches.size());
        assertEquals("Walmart", matches.get(0).name());
        assertEquals("20 Main Street, Boston, MA, USA", matches.get(0).details());
        assertEquals(new PlanAddress("20 Main Street, Boston, MA, USA", 42.36, -71.07,
                "openrouteservice", "osm:venue:1"), matches.get(0).location());
        assertEquals("Walmart", matches.get(1).name());
        assertEquals("55 School Street, Boston, MA, USA", matches.get(1).details());
        assertEquals(new PlanAddress("55 School Street, Boston, MA, USA", 42.38, -71.02,
                "openrouteservice", "osm:venue:2"), matches.get(1).location());
        server.verify();
    }

    @Test
    void usesTheSameCanonicalAddressForVenueAndStreetMatchesAtThatAddress() {
        expectGeocode().andRespond(withSuccess("""
                {"features":[
                  {"geometry":{"type":"Point","coordinates":[-71.07,42.36]},
                   "properties":{"gid":"osm:venue:1","name":"Walmart","label":"Walmart, Boston, MA, USA",
                   "layer":"venue","housenumber":"20","street":"Main Street"}},
                  {"geometry":{"type":"Point","coordinates":[-71.07,42.36]},
                   "properties":{"gid":"oa:address:20","label":"20 Main Street, Boston, MA, USA","layer":"address",
                   "match_type":"exact","accuracy":"point","locality":"Boston"}}
                ]}
                """, GEO_JSON));

        var matches = provider.search("20 Main Street, Boston", null);
        assertEquals(2, matches.size());
        var venue = matches.stream().filter(match -> "place".equals(match.kind())).findFirst().orElseThrow();
        var address = matches.stream().filter(match -> "address".equals(match.kind())).findFirst().orElseThrow();
        assertEquals("Walmart", venue.name());
        assertEquals("osm:venue:1", venue.location().providerLocationId());
        assertEquals("oa:address:20", address.location().providerLocationId());
        assertEquals(address.location().address(), venue.location().address());
        server.verify();
    }

    @Test
    void focusesDepotNameSearchOnJohnstownAndAcceptsTheExactCampusAmongLiveShapedFallbacks() {
        expectGeocode().andExpect(queryParam("layers", "venue"))
                .andExpect(queryParam("focus.point.lat", "40.3267"))
                .andExpect(queryParam("focus.point.lon", "-78.922"))
                .andExpect(request -> {
                    String query = request.getURI().getRawQuery();
                    assertTrue(query.contains("text=Pennsylvania%20Highlands%20Community%20College"));
                    assertFalse(query.contains("boundary."));
                })
                .andRespond(withSuccess("""
                        {"features":[
                          {"geometry":{"type":"Point","coordinates":[-1.5,52.0]},
                           "properties":{"gid":"osm:address:uk","name":"12 Highlands","label":"12 Highlands, England, UK",
                           "layer":"address","match_type":"fallback","confidence":0.8}},
                          {"geometry":{"type":"Point","coordinates":[-78.89,40.29]},
                           "properties":{"gid":"osm:venue:other","name":"Highlands Health Center","layer":"venue"}},
                          {"geometry":{"type":"Point","coordinates":[-78.8,100]},
                           "properties":{"gid":"osm:venue:1","name":"Pennsylvania Highlands Community College","layer":"venue"}},
                          {"geometry":{"type":"Point","coordinates":[-78.83,40.27]},
                           "properties":{"gid":"osm:venue:2","name":"Pennsylvania Highlands Community College",
                           "layer":"venue","locality":"Richland","region":"Pennsylvania","match_type":"fallback","confidence":0.8}},
                          {"geometry":{"type":"Point","coordinates":[-78.8,40.4]},
                           "properties":{"name":"Pennsylvania Highlands Community College","layer":"venue"}}
                        ]}
                        """, GEO_JSON));

        var matches = provider.search("Pennsylvania Highlands Community College", null);
        assertEquals(1, matches.size());
        assertEquals("Pennsylvania Highlands Community College", matches.getFirst().name());
        assertEquals("Richland, Pennsylvania", matches.getFirst().details());
        assertEquals("place", matches.getFirst().kind());
        assertEquals(new PlanAddress("Pennsylvania Highlands Community College, Richland, Pennsylvania",
                40.27, -78.83, "openrouteservice", "osm:venue:2"), matches.getFirst().location());
        server.verify();
    }

    @Test
    void keepsStreetAddressLookupAvailableWithoutARadius() {
        expectGeocode().andExpect(queryParam("focus.point.lat", "42.36"))
                .andExpect(queryParam("focus.point.lon", "-71.08"))
                .andExpect(request -> {
                    String query = request.getURI().getRawQuery();
                    assertTrue(query.contains("text=70%20School%20Street%2C%20Boston"));
                    assertFalse(query.contains("boundary.circle."));
                })
                .andRespond(withSuccess("""
                        {"features":[{"geometry":{"type":"Point","coordinates":[-71.02,42.38]},
                         "properties":{"gid":"oa:address:3","label":"70 School St, Boston, MA, USA",
                         "name":"70 School St","layer":"address","locality":"Boston","match_type":"exact","accuracy":"point"}}]}
                        """, GEO_JSON));

        var match = provider.search("70 School Street, Boston", new SearchArea(DEPOT.point(), null)).getFirst();
        assertNull(match.name());
        assertEquals("exact", match.quality());
        assertEquals(new PlanAddress("70 School St, Boston, MA, USA", 42.38, -71.02,
                "openrouteservice", "oa:address:3"), match.location());
        server.verify();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "700 Luzerne St, Johnstown, PA 15905|15905",
            "700 Luzerne Street, Johnstown, PA|"
    })
    void doesNotSubstituteCoarseOrWrongStreetMatchesForTheLuzerneAddress(String query, String postalCode) {
        expectGeocode().andExpect(queryParam("text", encode(query, UTF_8))).andRespond(withSuccess("""
                {"features":[
                  {"geometry":{"type":"Point","coordinates":[-78.92,40.33]},
                   "properties":{"layer":"locality","label":"Johnstown, PA, USA","match_type":"fallback","accuracy":"centroid"}},
                  {"geometry":{"type":"Point","coordinates":[-75.81,41.32]},
                   "properties":{"gid":"oa:address:wrong","layer":"address","name":"700 Luzerne Avenue","housenumber":"700",
                   "street":"Luzerne Avenue","locality":"Exeter","region_a":"PA","match_type":"exact","confidence":1,
                   "label":"700 Luzerne Avenue, Exeter, PA, USA"}}
                ]}
                """, GEO_JSON));
        expectStructuredLuzerne(postalCode).andRespond(withSuccess("{\"features\":[]}", GEO_JSON));

        assertEquals(List.of(), provider.search(query, null));
        server.verify();
    }

    @Test
    void triesStructuredLookupWhenPeliasOnlyInterpolatesTheNumberedAddress() {
        String response = """
                {"features":[{"geometry":{"type":"Point","coordinates":[-78.94,40.31]},
                  "properties":{"layer":"address","gid":"oa:address:mock-700","label":"700 Luzerne Street, Johnstown, PA, USA",
                   "housenumber":"700","street":"Luzerne Street","locality":"Johnstown","region_a":"PA",
                   "postalcode":"15905","accuracy":"point","match_type":"%s"}}]}
                """;
        var area = new SearchArea(new GeoPoint(40.3267, -78.922), 5);
        expectGeocode().andRespond(withSuccess(response.formatted("interpolated"), GEO_JSON));
        expectStructuredLuzerne("15905").andExpect(queryParam("boundary.circle.radius", "8.04672"))
                .andRespond(withSuccess(response.formatted("exact"), GEO_JSON));

        var candidates = provider.search("700 Luzerne St, Johnstown, PA 15905", area);
        assertEquals(1, candidates.size());
        assertEquals("exact", candidates.getFirst().quality());
        assertEquals("address", candidates.getFirst().kind());
        assertEquals("oa:address:mock-700", candidates.getFirst().location().providerLocationId());
        server.verify();
    }

    @Test
    void permitsExplicitInternationalPlaceSearchDespiteLocalFocus() {
        expectGeocode().andExpect(request -> assertFalse(request.getURI().getRawQuery().contains("boundary.country")))
                .andRespond(withSuccess("""
                        {"features":[
                          {"geometry":{"type":"Point","coordinates":[-78.92,40.33]},
                           "properties":{"gid":"osm:venue:pa","layer":"venue","name":"Waterstones",
                           "label":"Waterstones, Johnstown, PA, USA","locality":"Johnstown","country_a":"USA"}},
                          {"geometry":{"type":"Point","coordinates":[-0.14,51.51]},
                           "properties":{"gid":"osm:venue:gb","layer":"venue","name":"Waterstones",
                           "label":"Waterstones, London, England, UK","locality":"London","country_a":"GBR","country":"United Kingdom"}}
                        ]}
                        """, GEO_JSON));

        var matches = provider.search("Waterstones, London, UK", null);
        assertEquals(1, matches.size());
        assertEquals("osm:venue:gb", matches.getFirst().location().providerLocationId());
        server.verify();
    }

    private org.springframework.test.web.client.ResponseActions expectStructuredLuzerne(String postalCode) {
        var request = server.expect(response -> assertEquals("/pelias/v1/search/structured", response.getURI().getPath()))
                .andExpect(queryParam("address", "700%20Luzerne%20Street"))
                .andExpect(queryParam("locality", "Johnstown"))
                .andExpect(queryParam("region", "PA"))
                .andExpect(header(HttpHeaders.AUTHORIZATION, API_KEY));
        return postalCode == null
                ? request.andExpect(response -> assertFalse(response.getURI().getRawQuery().contains("postalcode=")))
                : request.andExpect(queryParam("postalcode", postalCode));
    }

    @Test
    void surfacesIncompleteSearchWhenNoLocationCanBeConfirmed() {
        expectGeocode().andRespond(withSuccess("""
                {"features":[{"geometry":{"type":"Point","coordinates":[-71.02,42.38]},
                  "properties":{"layer":"venue","name":"Walmart"}}]}
                """, GEO_JSON));

        var failure = assertFailure(Kind.INVALID_RESPONSE, () -> provider.search("Walmart", null));
        assertTrue(failure.getMessage().contains("full street address"));
        server.verify();
    }

    @Test
    void returnsNoMatchesForAnEmptyFeatureCollection() {
        expectGeocode().andRespond(withSuccess("{\"features\":[]}", GEO_JSON));

        assertEquals(List.of(), provider.search("Unknown"));
        server.verify();
    }

    @Test
    void requestsDrivingCostsInLocationOrderAndKeepsEachDirectionSeparate() {
        server.expect(requestTo(MATRIX_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, API_KEY))
                .andExpect(jsonPath("$.locations[0][0]").value(-71.08))
                .andExpect(jsonPath("$.locations[0][1]").value(42.36))
                .andExpect(jsonPath("$.locations[1][0]").value(-71.02))
                .andExpect(jsonPath("$.locations[1][1]").value(42.38))
                .andExpect(jsonPath("$.metrics[0]").value("duration"))
                .andExpect(jsonPath("$.metrics[1]").value("distance"))
                .andExpect(jsonPath("$.units").value("m"))
                .andRespond(withSuccess("""
                        {"durations":[[0,42.125],[55.2,0]],"distances":[[0,897.49],[1000.5,0]]}
                        """, MediaType.APPLICATION_JSON));

        var matrix = provider.matrix(List.of(DEPOT, STOP));
        assertEquals(Duration.ofMillis(42_125), matrix.cost(DEPOT.id(), STOP.id()).driveTime());
        assertEquals(897, matrix.cost(DEPOT.id(), STOP.id()).distanceMeters());
        assertEquals(Duration.ofMillis(55_200), matrix.cost(STOP.id(), DEPOT.id()).driveTime());
        assertEquals(1001, matrix.cost(STOP.id(), DEPOT.id()).distanceMeters());
        server.verify();
    }

    @Test
    void rejectsAnUnreachableDirectedPairWithoutReplacingIt() {
        server.expect(requestTo(MATRIX_URL)).andRespond(withSuccess("""
                {"durations":[[0,42],[null,0]],"distances":[[0,897],[null,0]]}
                """, MediaType.APPLICATION_JSON));

        assertFailure(Kind.UNREACHABLE, () -> provider.matrix(List.of(DEPOT, STOP)));
        server.verify();
    }

    @Test
    void batchesOperationalOriginsAndKeepsUnreachableCellsWithoutReverseCosts() {
        var vehicle = new RoutingLocation(new UUID(0, 3), new GeoPoint(42.37, -71.05));
        server.expect(requestTo(MATRIX_URL)).andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.locations[0][0]").value(-71.05))
                .andExpect(jsonPath("$.locations[1][0]").value(-71.02))
                .andExpect(jsonPath("$.locations[2][0]").value(-71.08))
                .andExpect(jsonPath("$.sources[0]").value(0))
                .andExpect(jsonPath("$.sources[1]").value(1))
                .andExpect(jsonPath("$.destinations[0]").value(2))
                .andExpect(jsonPath("$.destinations[1]").value(1))
                .andRespond(withSuccess("""
                        {"durations":[[12.5,null],[30,0]],"distances":[[189,null],[1100,0]]}
                        """, MediaType.APPLICATION_JSON));

        var costs = provider.dispatchCosts(List.of(vehicle, STOP), List.of(DEPOT, STOP));

        assertEquals(new TravelCost(Duration.ofMillis(12_500), 189), costs[0][0]);
        assertNull(costs[0][1]);
        assertEquals(new TravelCost(Duration.ofSeconds(30), 1100), costs[1][0]);
        server.verify();
    }

    @Test
    void distinguishesAnIncompleteOperationalCostFromAnUnreachablePair() {
        server.expect(requestTo(MATRIX_URL)).andRespond(withSuccess("""
                {"durations":[[null]],"distances":[[883]]}
                """, MediaType.APPLICATION_JSON));

        assertFailure(Kind.INVALID_RESPONSE, () -> provider.dispatchCosts(List.of(DEPOT), List.of(STOP)));
        server.verify();
    }

    @Test
    void rejectsAnIncompleteTravelMatrix() {
        server.expect(requestTo(MATRIX_URL)).andRespond(withSuccess("""
                {"durations":[[0,42],[12]],"distances":[[0,897],[1001,0]]}
                """, MediaType.APPLICATION_JSON));

        assertFailure(Kind.INVALID_RESPONSE, () -> provider.matrix(List.of(DEPOT, STOP)));
        server.verify();
    }

    @Test
    void sendsTheFixedWaypointOrderAndConvertsTheRoadLineToNamedCoordinates() {
        server.expect(requestTo(DIRECTIONS_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, API_KEY))
                .andExpect(jsonPath("$.coordinates[0][0]").value(-71.08))
                .andExpect(jsonPath("$.coordinates[0][1]").value(42.36))
                .andExpect(jsonPath("$.coordinates[1][0]").value(-71.02))
                .andExpect(jsonPath("$.coordinates[1][1]").value(42.38))
                .andExpect(jsonPath("$.coordinates[2][0]").value(-71.08))
                .andExpect(jsonPath("$.instructions").value(false))
                .andRespond(withSuccess("""
                        {"features":[{"geometry":{"type":"LineString",
                          "coordinates":[[-71.08,42.36],[-71.06,42.37],[-71.02,42.38],[-71.05,42.36],[-71.08,42.36]]
                        }}]}
                        """, GEO_JSON));

        var geometry = provider.directions(List.of(DEPOT.point(), STOP.point(), DEPOT.point()));
        assertEquals(List.of(DEPOT.point(), new GeoPoint(42.37, -71.06), STOP.point(),
                new GeoPoint(42.36, -71.05), DEPOT.point()), geometry);
        server.verify();
    }

    @Test
    void rejectsRoadGeometryThatIsNotALine() {
        server.expect(requestTo(DIRECTIONS_URL)).andRespond(withSuccess("""
                {"features":[{"geometry":{"type":"Point","coordinates":[-71.08,42.36]}}]}
                """, GEO_JSON));

        assertFailure(Kind.INVALID_RESPONSE, () -> provider.directions(List.of(DEPOT.point(), STOP.point())));
        server.verify();
    }

    @Test
    void slicesDetailedDirectionsAtWaypointsAndKeepsEachDirectedCost() {
        server.expect(requestTo(DIRECTIONS_URL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.instructions").value(true))
                .andExpect(jsonPath("$.coordinates.length()").value(3))
                .andRespond(withSuccess("""
                        {"features":[{"geometry":{"type":"LineString",
                          "coordinates":[[-71.08,42.36],[-71.06,42.37],[-71.02,42.38],[-71.05,42.36],[-71.08,42.36]]},
                          "properties":{"way_points":[0,2,4],"segments":[
                            {"duration":42.125,"distance":897.49}, {"duration":55.2,"distance":1000.5}]}}]}
                        """, GEO_JSON));

        var legs = provider.routeLegs(List.of(DEPOT.point(), STOP.point(), DEPOT.point()));

        assertEquals(2, legs.size());
        assertEquals(List.of(DEPOT.point(), new GeoPoint(42.37, -71.06), STOP.point()), legs.getFirst().coordinates());
        assertEquals(List.of(STOP.point(), new GeoPoint(42.36, -71.05), DEPOT.point()), legs.getLast().coordinates());
        assertEquals(new TravelCost(Duration.ofMillis(42_125), 897), legs.getFirst().cost());
        assertEquals(new TravelCost(Duration.ofMillis(55_200), 1001), legs.getLast().cost());
        server.verify();
    }

    @Test
    void allowsACoLocatedWaypointWithNoDriving() {
        server.expect(requestTo(DIRECTIONS_URL)).andRespond(withSuccess("""
                {"features":[{"geometry":{"type":"LineString","coordinates":[[-71.08,42.36],[-71.02,42.38]]},
                  "properties":{"way_points":[0,0,1],"segments":[
                    {"duration":0,"distance":0}, {"duration":11,"distance":130}]}}]}
                """, GEO_JSON));

        var legs = provider.routeLegs(List.of(DEPOT.point(), DEPOT.point(), STOP.point()));

        assertEquals(List.of(DEPOT.point(), DEPOT.point()), legs.getFirst().coordinates());
        assertEquals(new TravelCost(Duration.ZERO, 0), legs.getFirst().cost());
        assertEquals(List.of(DEPOT.point(), STOP.point()), legs.getLast().coordinates());
        server.verify();
    }

    @Test
    void rejectsDrivingWithoutRoadGeometryBetweenWaypoints() {
        server.expect(requestTo(DIRECTIONS_URL)).andRespond(withSuccess("""
                {"features":[{"geometry":{"type":"LineString","coordinates":[[-71.08,42.36],[-71.02,42.38]]},
                  "properties":{"way_points":[0,0,1],"segments":[
                    {"duration":8,"distance":100}, {"duration":11,"distance":130}]}}]}
                """, GEO_JSON));

        assertFailure(Kind.INVALID_RESPONSE, () -> provider.routeLegs(List.of(DEPOT.point(), STOP.point(), DEPOT.point())));
        server.verify();
    }

    @Test
    void recognizesTheProviderUnreachableErrorCode() {
        server.expect(requestTo(DIRECTIONS_URL)).andRespond(withStatus(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON).body("{\"error\":{\"code\":2009}}"));

        assertFailure(Kind.UNREACHABLE, () -> provider.directions(List.of(DEPOT.point(), STOP.point())));
        server.verify();
    }

    @Test
    void refusesProviderCallsWithoutTheKey() {
        var unconfigured = new OpenRouteServiceProvider(client, " ");
        assertFalse(unconfigured.configured());
        assertFailure(Kind.NOT_CONFIGURED, () -> unconfigured.search("Unknown"));
        server.verify();
    }

    @Test
    void translatesAuthenticationFailuresWithoutLeakingTheProviderResponse() {
        expectGeocode().andRespond(withStatus(HttpStatus.UNAUTHORIZED).body(API_KEY));

        var failure = assertFailure(Kind.AUTHENTICATION, () -> provider.search("Unknown"));
        assertFalse(failure.getMessage().contains(API_KEY));
        server.verify();
    }

    @Test
    void surfacesRateLimits() {
        expectGeocode().andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        assertFailure(Kind.RATE_LIMIT, () -> provider.search("Unknown"));
        server.verify();
    }

    @Test
    void surfacesServerErrors() {
        expectGeocode().andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertFailure(Kind.SERVICE_UNAVAILABLE, () -> provider.search("Unknown"));
        server.verify();
    }

    @Test
    void surfacesNetworkTimeouts() {
        expectGeocode().andRespond(withException(new SocketTimeoutException("mock timeout")));

        assertFailure(Kind.TIMEOUT, () -> provider.search("Unknown"));
        server.verify();
    }

    private org.springframework.test.web.client.ResponseActions expectGeocode() {
        return server.expect(request -> assertEquals("/pelias/v1/search", request.getURI().getPath()));
    }

    private GeographyException assertFailure(Kind kind, Runnable call) {
        var failure = assertThrows(GeographyException.class, call::run);
        assertEquals(kind, failure.kind());
        return failure;
    }
}
