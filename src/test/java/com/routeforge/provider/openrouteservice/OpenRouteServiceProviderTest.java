package com.routeforge.provider.openrouteservice;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.GeographyException;
import com.routeforge.provider.GeographyException.Kind;
import com.routeforge.provider.RoutingLocation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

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
    void mapsAddressCandidatesInProviderOrderAndIgnoresBroadMatches() {
        server.expect(request -> {
                    assertEquals("/pelias/v1/search", request.getURI().getPath());
                    assertTrue(request.getURI().getRawQuery().contains("text=A%20%26%20B%20%2B%20Caf%C3%A9"));
                    assertFalse(request.getURI().toString().contains(API_KEY));
                }).andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, API_KEY))
                .andRespond(withSuccess("""
                        {"features":[
                          {"geometry":{"type":"Point","coordinates":[-71.08,42.36]},
                           "properties":{"gid":"osm:venue:1","label":"First match, Boston","layer":"venue"}},
                          {"geometry":{"type":"Point","coordinates":[-71.07,42.35]},
                           "properties":{"gid":"osm:locality:2","label":"Boston","layer":"locality"}},
                          {"geometry":{"type":"Point","coordinates":[-71.02,42.38]},
                           "properties":{"gid":"osm:address:3","label":"Second match, Boston","layer":"address"}}
                        ]}
                        """, GEO_JSON));

        assertEquals(List.of(
                new PlanAddress("First match, Boston", 42.36, -71.08, "openrouteservice", "osm:venue:1"),
                new PlanAddress("Second match, Boston", 42.38, -71.02, "openrouteservice", "osm:address:3")),
                provider.search("A & B + Café"));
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
