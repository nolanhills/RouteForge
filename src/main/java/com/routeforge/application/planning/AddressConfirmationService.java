package com.routeforge.application.planning;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.provider.GeographyException;
import com.routeforge.provider.GeographyProvider;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class AddressConfirmationService {
    private final GeographyProvider provider;
    private final RecentValues<UUID, PlanAddress> candidates =
            new RecentValues<>(192, Duration.ofMinutes(10), Clock.systemUTC());
    private final RecentValues<PlanAddress, Boolean> confirmations =
            new RecentValues<>(192, Duration.ofHours(12), Clock.systemUTC());

    public AddressConfirmationService(GeographyProvider provider) {
        this.provider = provider;
    }

    public List<AddressCandidate> search(String query) {
        String address = PlanAddress.requiredText(query, "Address to search", 500);
        if (!provider.configured()) {
            throw ProviderPlanningService.missingCredentials();
        }
        return provider.search(address).stream().limit(6).map(location -> {
            if (!matchesProvider(location)) {
                throw new GeographyException(GeographyException.Kind.INVALID_RESPONSE,
                        "The address service did not return usable location details. Try searching again.");
            }
            UUID id = UUID.randomUUID();
            candidates.put(id, location);
            return new AddressCandidate(id, location);
        }).toList();
    }

    public PlanAddress confirm(UUID candidateId) {
        PlanAddress location = candidates.consume(candidateId);
        if (location == null) {
            throw new PlanFailure(PlanFailure.Kind.CANDIDATE_EXPIRED,
                    "This address choice has expired. Search for the address again and confirm a match.");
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

    public record AddressCandidate(UUID candidateId, PlanAddress location) {}
}
