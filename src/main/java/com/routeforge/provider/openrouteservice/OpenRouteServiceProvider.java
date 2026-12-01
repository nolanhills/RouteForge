package com.routeforge.provider.openrouteservice;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.GeographyException;
import com.routeforge.provider.GeographyException.Kind;
import com.routeforge.provider.GeographyProvider;
import com.routeforge.provider.RoutingLocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

@Component
public final class OpenRouteServiceProvider implements GeographyProvider {
    private static final String NAME = "openrouteservice";
    private static final String GEOCODE = "/pelias/v1/search";
    private static final String MATRIX = "/openrouteservice/v2/matrix/driving-car";
    private static final String DIRECTIONS = "/openrouteservice/v2/directions/driving-car/geojson";
    private static final MediaType GEO_JSON = MediaType.parseMediaType("application/geo+json");
    private static final int MAX_MATRIX_CELLS = 3_500;
    private static final int MAX_WAYPOINTS = 50;
    private static final int MAX_ADDRESS_MATCHES = 5;
    private static final long MAX_LEG_COST = Long.MAX_VALUE / 32;

    private final RestClient client;
    private final String apiKey;

    @Autowired
    public OpenRouteServiceProvider(
            @Value("${routeforge.ors.api-key:${ROUTEFORGE_ORS_API_KEY:}}") String apiKey,
            @Value("${routeforge.ors.base-url:${ROUTEFORGE_ORS_BASE_URL:https://api.heigit.org}}") String baseUrl,
            @Value("${routeforge.ors.timeout:${ROUTEFORGE_ORS_TIMEOUT:PT10S}}") Duration timeout) {
        this(buildClient(baseUrl, timeout), apiKey);
    }

    OpenRouteServiceProvider(RestClient client, String apiKey) {
        this.client = client;
        this.apiKey = apiKey.strip();
    }

    @Override
    public boolean configured() {
        return !apiKey.isEmpty();
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String attribution() {
        return "© openrouteservice.org by HeiGIT | Map data © OpenStreetMap contributors";
    }

    @Override
    public List<PlanAddress> search(String query) {
        String text = PlanAddress.requiredText(query, "Search address", 500);
        JsonNode response = request(() -> client.get()
                .uri(uri -> uri.path(GEOCODE)
                        .queryParam("text", "{text}")
                        .queryParam("layers", "address,venue")
                        .queryParam("size", MAX_ADDRESS_MATCHES)
                        .build(text))
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .accept(MediaType.APPLICATION_JSON, GEO_JSON)
                .retrieve().body(JsonNode.class));

        JsonNode features = response.path("features");
        if (!features.isArray()) {
            throw invalidResponse("Address search returned an invalid list of matches.");
        }
        List<PlanAddress> candidates = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode feature : features) {
            JsonNode properties = feature.path("properties");
            String layer = properties.path("layer").stringValue("");
            if (!layer.isBlank() && !"address".equals(layer) && !"venue".equals(layer)) {
                // Pelias can fall back to broader geography even if we request exact destinations.
                continue;
            }
            JsonNode geometry = feature.path("geometry");
            if (!"Point".equals(geometry.path("type").stringValue(""))) {
                throw invalidResponse("A returned address did not include a usable point.");
            }
            GeoPoint point = point(geometry.path("coordinates"));
            String id = properties.path("gid").stringValue("");
            String label = properties.path("label").stringValue("");
            if (id.isBlank() || label.isBlank()) {
                throw invalidResponse("A returned address was missing its label or identifier.");
            }
            if (seen.add(id)) {
                try {
                    candidates.add(new PlanAddress(label, point.latitude(), point.longitude(), NAME, id));
                } catch (IllegalArgumentException invalid) {
                    throw invalidResponse("A returned address was not usable.");
                }
            }
            if (candidates.size() == MAX_ADDRESS_MATCHES) {
                break;
            }
        }
        return List.copyOf(candidates);
    }

    @Override
    public TravelMatrix matrix(List<RoutingLocation> locations) {
        List<RoutingLocation> ordered = List.copyOf(locations);
        int size = ordered.size();
        if (size < 2 || (long) size * size > MAX_MATRIX_CELLS) {
            throw new IllegalArgumentException("The travel matrix needs at least two locations within the provider's matrix limit.");
        }
        List<UUID> ids = ordered.stream().map(RoutingLocation::id).toList();
        if (new HashSet<>(ids).size() != size) {
            throw new IllegalArgumentException("Routing locations must have distinct IDs.");
        }

        JsonNode response = post(MATRIX, Map.of(
                "locations", ordered.stream().map(location -> longitudeFirst(location.point())).toList(),
                "metrics", List.of("duration", "distance"),
                "units", "m"), MediaType.APPLICATION_JSON);
        JsonNode durations = response.path("durations");
        JsonNode distances = response.path("distances");
        checkMatrixArray(durations, size);
        checkMatrixArray(distances, size);

        TravelCost[][] costs = new TravelCost[size][size];
        for (int origin = 0; origin < size; origin++) {
            JsonNode durationRow = durations.path(origin);
            JsonNode distanceRow = distances.path(origin);
            checkMatrixArray(durationRow, size);
            checkMatrixArray(distanceRow, size);
            for (int destination = 0; destination < size; destination++) {
                JsonNode duration = durationRow.path(destination);
                JsonNode distance = distanceRow.path(destination);
                if (duration.isNull() || distance.isNull()) {
                    throw new GeographyException(Kind.UNREACHABLE,
                            "The provider could not find a driving route between two locations. Check the depot and delivery addresses.");
                }
                costs[origin][destination] = new TravelCost(
                        Duration.ofMillis(costValue(duration, 3)), costValue(distance, 0));
            }
        }
        return new TravelMatrix(ids, costs);
    }

    @Override
    public List<GeoPoint> directions(List<GeoPoint> waypoints) {
        List<GeoPoint> ordered = List.copyOf(waypoints);
        if (ordered.size() < 2 || ordered.size() > MAX_WAYPOINTS) {
            throw new IllegalArgumentException("Directions require between 2 and 50 waypoints.");
        }
        JsonNode response = post(DIRECTIONS, Map.of(
                "coordinates", ordered.stream().map(OpenRouteServiceProvider::longitudeFirst).toList(),
                "instructions", false), GEO_JSON);
        JsonNode features = response.path("features");
        if (!features.isArray()) {
            throw invalidResponse("Directions returned an invalid route.");
        }
        if (features.isEmpty()) {
            throw new GeographyException(Kind.UNREACHABLE, "The provider could not draw this driving route.");
        }
        JsonNode geometry = features.path(0).path("geometry");
        JsonNode coordinates = geometry.path("coordinates");
        if (features.size() != 1 || !"LineString".equals(geometry.path("type").stringValue(""))
                || !coordinates.isArray() || coordinates.size() < 2) {
            throw invalidResponse("Directions did not contain a usable road line.");
        }
        List<GeoPoint> points = new ArrayList<>(coordinates.size());
        for (JsonNode coordinate : coordinates) {
            points.add(point(coordinate));
        }
        return List.copyOf(points);
    }

    private JsonNode post(String path, Map<String, ?> body, MediaType format) {
        return request(() -> client.post().uri(path).header(HttpHeaders.AUTHORIZATION, apiKey)
                .contentType(MediaType.APPLICATION_JSON).accept(format).body(body)
                .retrieve().body(JsonNode.class));
    }

    private JsonNode request(Supplier<JsonNode> operation) {
        if (!configured()) {
            throw new GeographyException(Kind.NOT_CONFIGURED,
                    "Routing is not configured. Set ROUTEFORGE_ORS_API_KEY and restart RouteForge.");
        }
        try {
            JsonNode response = operation.get();
            if (response == null || !response.isObject()) {
                throw invalidResponse("The geographic provider returned an empty or invalid response.");
            }
            return response;
        } catch (RestClientResponseException failure) {
            throw statusFailure(failure);
        } catch (ResourceAccessException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof HttpTimeoutException || cause instanceof SocketTimeoutException) {
                    throw timeout();
                }
            }
            throw new GeographyException(Kind.SERVICE_UNAVAILABLE,
                    "The geographic provider could not be reached. Check your connection and try again.");
        } catch (RestClientException failure) {
            throw invalidResponse("The geographic provider returned a response RouteForge could not read.");
        }
    }

    private static GeographyException statusFailure(RestClientResponseException failure) {
        int status = failure.getStatusCode().value();
        if (status == 401 || status == 403) {
            return new GeographyException(Kind.AUTHENTICATION,
                    "The geographic provider rejected the API key. Check your HeiGIT API settings.");
        }
        if (status == 429) {
            return new GeographyException(Kind.RATE_LIMIT,
                    "The geographic provider's request limit was reached. Try again later or check your HeiGIT quota.");
        }
        if (status == 408 || status == 504) {
            return timeout();
        }
        if (status >= 500) {
            return new GeographyException(Kind.SERVICE_UNAVAILABLE,
                    "The geographic provider is temporarily unavailable. Try again later.");
        }
        int providerCode = providerErrorCode(failure);
        if (providerCode == 2009 || providerCode == 2010 || providerCode == 2016 || providerCode == 6010) {
            return new GeographyException(Kind.UNREACHABLE,
                    "The geographic provider could not route these locations. Check the depot and delivery addresses.");
        }
        if (status == 413 || providerCode == 2004 || providerCode == 6004 || providerCode == 6020) {
            return new GeographyException(Kind.UNREACHABLE,
                    "This plan exceeds the provider's routing limits. Try a smaller service area or fewer stops.");
        }
        return invalidResponse("The geographic provider rejected the request. Check the locations and provider configuration.");
    }

    private static int providerErrorCode(RestClientResponseException failure) {
        try {
            JsonNode body = failure.getResponseBodyAs(JsonNode.class);
            return body == null ? 0 : body.path("error").path("code").asInt(0);
        } catch (RestClientException | IllegalStateException ignored) {
            return 0;
        }
    }

    private static GeographyException timeout() {
        return new GeographyException(Kind.TIMEOUT, "The geographic provider took too long to respond. Try again.");
    }

    private static GeographyException invalidResponse(String message) {
        return new GeographyException(Kind.INVALID_RESPONSE, message);
    }

    private static void checkMatrixArray(JsonNode array, int size) {
        if (!array.isArray() || array.size() != size) {
            throw invalidResponse("The geographic provider returned an incomplete travel matrix.");
        }
    }

    private static long costValue(JsonNode node, int decimalShift) {
        if (!node.isNumber() || !Double.isFinite(node.doubleValue())) {
            throw invalidResponse("The travel matrix contained an invalid distance or duration.");
        }
        try {
            BigDecimal value = node.decimalValue();
            long rounded = value.movePointRight(decimalShift).setScale(0, RoundingMode.HALF_UP).longValueExact();
            if (value.signum() < 0 || rounded > MAX_LEG_COST) {
                throw invalidResponse("The travel matrix contained an out-of-range distance or duration.");
            }
            return rounded;
        } catch (ArithmeticException overflow) {
            throw invalidResponse("The travel matrix contained an out-of-range distance or duration.");
        }
    }

    private static GeoPoint point(JsonNode pair) {
        if (!pair.isArray() || pair.size() < 2 || !pair.path(0).isNumber() || !pair.path(1).isNumber()) {
            throw invalidResponse("The geographic provider returned an invalid coordinate.");
        }
        try {
            return new GeoPoint(pair.path(1).doubleValue(), pair.path(0).doubleValue());
        } catch (IllegalArgumentException invalid) {
            throw invalidResponse("The geographic provider returned an out-of-range coordinate.");
        }
    }

    private static List<Double> longitudeFirst(GeoPoint point) {
        return List.of(point.longitude(), point.latitude());
    }

    private static RestClient buildClient(String baseUrl, Duration timeout) {
        URI uri = URI.create(baseUrl.strip());
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
        boolean loopback = Set.of("localhost", "127.0.0.1", "[::1]").contains(host);
        if (host.isEmpty() || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !("https".equalsIgnoreCase(uri.getScheme()) || (loopback && "http".equalsIgnoreCase(uri.getScheme())))) {
            throw new IllegalArgumentException("The geographic provider URL must use HTTPS or loopback HTTP.");
        }
        HttpClient http = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
        JdkClientHttpRequestFactory requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(timeout);
        return RestClient.builder().baseUrl(uri.toString()).requestFactory(requests).build();
    }
}
