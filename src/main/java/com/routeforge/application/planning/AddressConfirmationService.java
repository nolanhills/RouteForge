package com.routeforge.application.planning;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.GeographyException;
import com.routeforge.provider.GeographyProvider;
import com.routeforge.provider.SearchArea;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AddressConfirmationService {
    private static final int MAX_CANDIDATES = 6;
    private final GeographyProvider provider;
    private final RecentValues<UUID, PlanAddress> candidates =
            new RecentValues<>(192, Duration.ofMinutes(10), Clock.systemUTC());
    private final RecentValues<PlanAddress, Boolean> confirmations =
            new RecentValues<>(192, Duration.ofHours(12), Clock.systemUTC());

    public AddressConfirmationService(GeographyProvider provider) {
        this.provider = provider;
    }

    public List<AddressCandidate> search(String query, SearchArea area) {
        String text = PlanAddress.requiredText(query, "Place name or address to search", 500);
        if (!provider.configured()) {
            throw ProviderPlanningService.missingCredentials();
        }
        List<AddressCandidate> results = new ArrayList<>();
        for (GeographyProvider.PlaceMatch match : provider.search(text, area)) {
            PlanAddress location = match.location();
            if (!matchesProvider(location)) {
                throw new GeographyException(GeographyException.Kind.INVALID_RESPONSE,
                        "The geographic provider did not return usable location details. Try searching again.");
            }
            Double distance = null;
            if (area != null) {
                distance = area.straightLineDistanceMeters(new GeoPoint(location.latitude(), location.longitude()));
                if (area.radiusMiles() != null && distance > area.radiusKilometers() * 1_000) {
                    continue;
                }
            }
            UUID id = UUID.randomUUID();
            candidates.put(id, location);
            results.add(new AddressCandidate(id, location, match.name(), match.details(), distance,
                    match.kind(), match.quality()));
            if (results.size() == MAX_CANDIDATES) {
                break;
            }
        }
        return List.copyOf(results);
    }

    public PlanAddress confirm(UUID candidateId) {
        PlanAddress location = candidates.consume(candidateId);
        if (location == null) {
            throw new PlanFailure(PlanFailure.Kind.CANDIDATE_EXPIRED,
                    "This location choice has expired. Search again and confirm a match.");
        }
        confirmations.put(location, Boolean.TRUE);
        return location;
    }

    /** Provider locations are accepted only as confirmed details, or unchanged from the saved plan. */
    void requireNewLocationsConfirmed(PlanContent content, PlanContent previous) {
        requireConfirmed(content.depot(), previous == null ? null : previous.depot());
        Map<UUID, PlanAddress> previousStops = new HashMap<>();
        if (previous != null) {
            for (PlanContent.Stop stop : previous.stops()) {
                previousStops.put(stop.id(), stop.location());
            }
        }
        for (PlanContent.Stop stop : content.stops()) {
            requireConfirmed(stop.location(), previousStops.get(stop.id()));
        }
    }

    private void requireConfirmed(PlanAddress location, PlanAddress previous) {
        if (matchesProvider(location) && !location.equals(previous) && confirmations.get(location) == null) {
            throw new IllegalArgumentException("Look up and confirm this address before saving: " + location.address());
        }
    }

    private boolean matchesProvider(PlanAddress location) {
        return location != null && provider.name().equalsIgnoreCase(location.provider());
    }

    public record AddressCandidate(UUID candidateId, PlanAddress location, String name, String details,
                                   Double straightLineDistanceMeters, String kind, String quality) {}
}
