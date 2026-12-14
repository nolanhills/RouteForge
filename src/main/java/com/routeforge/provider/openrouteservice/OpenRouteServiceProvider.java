package com.routeforge.provider.openrouteservice;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.GeographyException;
import com.routeforge.provider.GeographyException.Kind;
import com.routeforge.provider.GeographyProvider;
import com.routeforge.provider.RoutingLocation;
import com.routeforge.provider.SearchArea;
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
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Component
public final class OpenRouteServiceProvider implements GeographyProvider {
    private static final String NAME = "openrouteservice";
    private static final String GEOCODE = "/pelias/v1/search";
    private static final String STRUCTURED_GEOCODE = GEOCODE + "/structured";
    private static final GeoPoint DEFAULT_SEARCH_FOCUS = new GeoPoint(40.3267, -78.9220);
    private static final String MATRIX = "/openrouteservice/v2/matrix/driving-car";
    private static final String DIRECTIONS = "/openrouteservice/v2/directions/driving-car/geojson";
    private static final MediaType GEO_JSON = MediaType.parseMediaType("application/geo+json");
    private static final int MAX_MATRIX_CELLS = 3_500;
    private static final int MAX_WAYPOINTS = 50;
    private static final int MAX_PLACE_MATCHES = 5;
    private static final int PROVIDER_SEARCH_SIZE = 10;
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
        return search(query, null).stream().map(PlaceMatch::location).toList();
    }

    @Override
    public List<PlaceMatch> search(String query, SearchArea area) {
        String text = PlanAddress.requiredText(query, "Place or address to search", 500);
        var lookup = new PeliasQuery(text);
        GeoPoint focus = area == null ? DEFAULT_SEARCH_FOCUS : area.center();
        String layers = lookup.addressSearch() ? "address,venue" : "venue";
        var matches = new ArrayList<>(searchMatches(GEOCODE, Map.of("text", text), layers, lookup, focus, area));
        if (lookup.addressSearch() && matches.stream().noneMatch(match -> "exact".equals(match.place().quality()))) {
            Map<String, String> fields = lookup.structuredParameters();
            if (!fields.isEmpty()) {
                matches.addAll(searchMatches(STRUCTURED_GEOCODE, fields, layers, lookup, focus, area));
            } else if (lookup.fallbackText() != null) {
                matches.addAll(searchMatches(GEOCODE, Map.of("text", lookup.fallbackText()), layers, lookup, focus, area));
            }
        }
        Set<String> seen = new HashSet<>();
        return matches.stream().sorted(Comparator.comparingDouble(RankedMatch::score).reversed())
                .map(RankedMatch::place)
                .filter(match -> seen.add(match.location().providerLocationId()))
                .limit(MAX_PLACE_MATCHES).toList();
    }

    private List<RankedMatch> searchMatches(String path, Map<String, String> parameters, String layers,
                                            PeliasQuery lookup, GeoPoint focus, SearchArea area) {
        JsonNode response = request(() -> client.get()
                .uri(uri -> {
                    uri.path(path).queryParam("layers", layers).queryParam("size", PROVIDER_SEARCH_SIZE)
                            .queryParam("focus.point.lat", focus.latitude())
                            .queryParam("focus.point.lon", focus.longitude());
                    parameters.keySet().forEach(key -> uri.queryParam(key, "{" + key + "}"));
                    if (area != null && area.radiusMiles() != null) {
                        uri.queryParam("boundary.circle.lat", focus.latitude())
                                .queryParam("boundary.circle.lon", focus.longitude())
                                .queryParam("boundary.circle.radius", area.radiusKilometers());
                    }
                    return uri.build(parameters);
                })
                .header(HttpHeaders.AUTHORIZATION, apiKey)
                .accept(MediaType.APPLICATION_JSON, GEO_JSON)
                .retrieve().body(JsonNode.class));

        JsonNode features = response.path("features");
        if (!features.isArray()) {
            throw invalidResponse("Location search returned an invalid list of matches.");
        }
        List<RankedMatch> candidates = new ArrayList<>();
        boolean unusableMatch = false;
        boolean usableMatch = false;
        for (JsonNode feature : features) {
            JsonNode properties = feature.path("properties");
            String layer = properties.path("layer").stringValue("");
            if (!layer.isBlank() && !"address".equals(layer) && !"venue".equals(layer)) {
                // Pelias can fall back to broader geography even if we request exact destinations.
                continue;
            }
            try {
                boolean venue = "venue".equals(layer);
                GeoPoint point = searchPoint(feature.path("geometry"));
                var assessment = lookup.assess(properties, venue, point, focus);
                if (assessment != null) {
                    var match = placeMatch(point, properties, venue, assessment.quality());
                    candidates.add(new RankedMatch(match, assessment.score()));
                }
                usableMatch = true;
            } catch (GeographyException | IllegalArgumentException invalid) {
                unusableMatch = true;
            }
        }
        if (!usableMatch && unusableMatch) {
            throw invalidResponse("The location service returned incomplete results. Try a full street address or add a city.");
        }
        return List.copyOf(candidates);
    }

    private static GeoPoint searchPoint(JsonNode geometry) {
        if (!"Point".equals(geometry.path("type").stringValue(""))) {
            throw invalidResponse("The location service returned a match without a point.");
        }
        return point(geometry.path("coordinates"));
    }

    private static PlaceMatch placeMatch(GeoPoint point, JsonNode properties, boolean venue, String quality) {
        String id = PlanAddress.requiredText(text(properties, "gid"), "Provider location ID", 255);
        String label = text(properties, "label");
        String name = text(properties, "name");
        String street = text(properties, "street");
        String houseNumber = text(properties, "housenumber");
        if (!street.isEmpty()) {
            street = join(" ", houseNumber, street);
        }

        if (!venue) {
            boolean hasNumberedStreet = !houseNumber.isEmpty() && !street.isEmpty();
            String addressLine = hasNumberedStreet || name.isEmpty() ? street : name;
            String address = label.isEmpty() && !addressLine.isEmpty() ? join(", ", addressLine, locality(properties)) : label;
            return new PlaceMatch(new PlanAddress(address, point.latitude(), point.longitude(), NAME, id),
                    null, null, "address", quality);
        }

        String details = label;
        if (!name.isEmpty() && label.equalsIgnoreCase(name)) {
            details = "";
        } else if (!name.isEmpty() && label.regionMatches(true, 0, name + ",", 0, name.length() + 1)) {
            details = label.substring(name.length() + 1).strip();
        }
        if (details.isEmpty()) {
            details = locality(properties);
        }
        if (!street.isEmpty() && !details.equalsIgnoreCase(street)
                && !details.regionMatches(true, 0, street + ",", 0, street.length() + 1)) {
            details = join(", ", street, details);
        }
        String address = street.isEmpty() || houseNumber.isEmpty() ? join(", ", name, details) : details;
        var location = new PlanAddress(address, point.latitude(), point.longitude(), NAME, id);
        return new PlaceMatch(location, name.isEmpty() ? null : name, details.isEmpty() ? null : details, "place", quality);
    }

    private record RankedMatch(PlaceMatch place, double score) {}

    private static String locality(JsonNode properties) {
        String locality = text(properties, "locality");
        if (locality.isEmpty()) {
            locality = text(properties, "localadmin");
        }
        return join(", ", locality, join(" ", text(properties, "region"), text(properties, "postalcode")),
                text(properties, "country"));
    }

    private static String text(JsonNode properties, String key) {
        JsonNode value = properties.path(key);
        return value.isNumber() ? value.toString() : value.stringValue("").strip();
    }

    private static String join(String separator, String... parts) {
        return Stream.of(parts).filter(part -> !part.isEmpty()).collect(Collectors.joining(separator));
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
        return new TravelMatrix(ids, readCosts(response, size, size, false));
    }

    @Override
    public TravelCost[][] dispatchCosts(List<RoutingLocation> origins, List<RoutingLocation> destinations) {
        int rows = origins.size();
        int columns = destinations.size();
        if (rows == 0 || columns == 0 || (long) rows * columns > MAX_MATRIX_CELLS) {
            throw new IllegalArgumentException("Dispatch routing needs origins and destinations within the provider's matrix limit.");
        }

        Map<GeoPoint, Integer> indexes = new LinkedHashMap<>();
        List<Integer> sources = locationIndexes(origins, indexes);
        List<Integer> targets = locationIndexes(destinations, indexes);
        JsonNode response = post(MATRIX, Map.of(
                "locations", indexes.keySet().stream().map(OpenRouteServiceProvider::longitudeFirst).toList(),
                "sources", sources, "destinations", targets,
                "metrics", List.of("duration", "distance"), "units", "m"), MediaType.APPLICATION_JSON);
        return readCosts(response, rows, columns, true);
    }

    private static List<Integer> locationIndexes(List<RoutingLocation> locations, Map<GeoPoint, Integer> indexes) {
        return locations.stream().map(location -> indexes.computeIfAbsent(location.point(), key -> indexes.size())).toList();
    }

    private static TravelCost[][] readCosts(JsonNode response, int rows, int columns, boolean allowUnreachable) {
        JsonNode durations = response.path("durations");
        JsonNode distances = response.path("distances");
        checkMatrixArray(durations, rows);
        checkMatrixArray(distances, rows);

        TravelCost[][] costs = new TravelCost[rows][columns];
        for (int origin = 0; origin < rows; origin++) {
            JsonNode durationRow = durations.path(origin);
            JsonNode distanceRow = distances.path(origin);
            checkMatrixArray(durationRow, columns);
            checkMatrixArray(distanceRow, columns);
            for (int destination = 0; destination < columns; destination++) {
                JsonNode duration = durationRow.path(destination);
                JsonNode distance = distanceRow.path(destination);
                if (duration.isNull() || distance.isNull()) {
                    if (allowUnreachable && duration.isNull() && distance.isNull()) continue;
                    if (allowUnreachable) throw invalidResponse("The provider returned an incomplete road cost.");
                    throw new GeographyException(Kind.UNREACHABLE,
                            "The provider could not find a driving route between two locations. Check the depot and delivery addresses.");
                }
                costs[origin][destination] = new TravelCost(
                        Duration.ofMillis(costValue(duration, 3)), costValue(distance, 0));
            }
        }
        return costs;
    }

    @Override
    public List<GeoPoint> directions(List<GeoPoint> waypoints) {
        return roadLine(routeFeature(waypoints, false));
    }

    @Override
    public List<RoadLeg> routeLegs(List<GeoPoint> waypoints) {
        // ORS emits segment costs only when instructions are requested.
        JsonNode feature = routeFeature(waypoints, true);
        List<GeoPoint> coordinates = roadLine(feature);
        JsonNode properties = feature.path("properties");
        JsonNode segments = properties.path("segments");
        JsonNode indices = properties.path("way_points");
        if (!segments.isArray() || segments.size() != waypoints.size() - 1
                || !indices.isArray() || indices.size() != waypoints.size()
                || waypointIndex(indices.path(0), coordinates.size()) != 0
                || waypointIndex(indices.path(indices.size() - 1), coordinates.size()) != coordinates.size() - 1) {
            throw invalidResponse("Directions did not identify every delivery leg.");
        }

        List<RoadLeg> legs = new ArrayList<>(segments.size());
        int start = 0;
        for (int index = 0; index < segments.size(); index++) {
            int end = waypointIndex(indices.path(index + 1), coordinates.size());
            if (end < start) {
                throw invalidResponse("Directions returned the delivery legs out of order.");
            }
            JsonNode segment = segments.path(index);
            var cost = new TravelCost(Duration.ofMillis(costValue(segment.path("duration"), 3)),
                    costValue(segment.path("distance"), 0));
            if (end == start) {
                if (!cost.driveTime().isZero() || cost.distanceMeters() != 0) {
                    throw invalidResponse("Directions did not contain a road line for every driving leg.");
                }
                GeoPoint position = coordinates.get(start);
                legs.add(new RoadLeg(cost, List.of(position, position)));
            } else {
                legs.add(new RoadLeg(cost, coordinates.subList(start, end + 1)));
            }
            start = end;
        }
        return List.copyOf(legs);
    }

    private JsonNode routeFeature(List<GeoPoint> waypoints, boolean instructions) {
        List<GeoPoint> ordered = List.copyOf(waypoints);
        if (ordered.size() < 2 || ordered.size() > MAX_WAYPOINTS) {
            throw new IllegalArgumentException("Directions require between 2 and 50 waypoints.");
        }
        JsonNode response = post(DIRECTIONS, Map.of(
                "coordinates", ordered.stream().map(OpenRouteServiceProvider::longitudeFirst).toList(),
                "instructions", instructions), GEO_JSON);
        JsonNode features = response.path("features");
        if (!features.isArray()) {
            throw invalidResponse("Directions returned an invalid route.");
        }
        if (features.isEmpty()) {
            throw new GeographyException(Kind.UNREACHABLE, "The provider could not draw this driving route.");
        }
        if (features.size() != 1) {
            throw invalidResponse("Directions returned more than one driving route.");
        }
        return features.path(0);
    }

    private static List<GeoPoint> roadLine(JsonNode feature) {
        JsonNode geometry = feature.path("geometry");
        JsonNode coordinates = geometry.path("coordinates");
        if (!"LineString".equals(geometry.path("type").stringValue(""))
                || !coordinates.isArray() || coordinates.size() < 2) {
            throw invalidResponse("Directions did not contain a usable road line.");
        }
        List<GeoPoint> points = new ArrayList<>(coordinates.size());
        for (JsonNode coordinate : coordinates) {
            points.add(point(coordinate));
        }
        return List.copyOf(points);
    }

    private static int waypointIndex(JsonNode node, int pointCount) {
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw invalidResponse("Directions returned an invalid delivery waypoint.");
        }
        int index = node.intValue();
        if (index < 0 || index >= pointCount) {
            throw invalidResponse("Directions returned an out-of-range delivery waypoint.");
        }
        return index;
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
            throw invalidResponse("The routing data contained an invalid distance or duration.");
        }
        try {
            BigDecimal value = node.decimalValue();
            long rounded = value.movePointRight(decimalShift).setScale(0, RoundingMode.HALF_UP).longValueExact();
            if (value.signum() < 0 || rounded > MAX_LEG_COST) {
                throw invalidResponse("The routing data contained an out-of-range distance or duration.");
            }
            return rounded;
        } catch (ArithmeticException overflow) {
            throw invalidResponse("The routing data contained an out-of-range distance or duration.");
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
