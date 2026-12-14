package com.routeforge.domain.routing;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** An immutable all-pairs snapshot. Rows are origins and columns are destinations. */
public final class TravelMatrix {
    private final Map<UUID, Integer> indexes;
    private final TravelCost[][] costs;

    public TravelMatrix(List<UUID> locationIds, TravelCost[][] costs) {
        this(locationIds, costs, false);
    }

    /** Operational routing may have unreachable or unrequested directed pairs. */
    public static TravelMatrix withUnreachableEdges(List<UUID> locationIds, TravelCost[][] costs) {
        return new TravelMatrix(locationIds, costs, true);
    }

    private TravelMatrix(List<UUID> locationIds, TravelCost[][] costs, boolean allowUnreachable) {
        List<UUID> locations = List.copyOf(locationIds);
        Objects.requireNonNull(costs, "Travel costs are required");
        int size = locations.size();
        if (size == 0 || costs.length != size) {
            throw new IllegalArgumentException("Provide one matrix row per location and at least one location");
        }

        Map<UUID, Integer> locationIndexes = new HashMap<>();
        this.costs = new TravelCost[size][];
        for (int origin = 0; origin < size; origin++) {
            UUID originId = locations.get(origin);
            if (locationIndexes.putIfAbsent(originId, origin) != null) {
                throw new IllegalArgumentException("Duplicate matrix location: " + originId);
            }
            TravelCost[] row = costs[origin];
            if (row == null || row.length != size) {
                throw new IllegalArgumentException("Provide one cost per destination for origin " + originId);
            }
            TravelCost[] snapshotRow = row.clone();
            for (int destination = 0; destination < size; destination++) {
                if (!allowUnreachable && snapshotRow[destination] == null) {
                    throw new IllegalArgumentException("Missing travel cost from " + originId
                            + " to " + locations.get(destination));
                }
            }
            this.costs[origin] = snapshotRow;
        }
        this.indexes = Map.copyOf(locationIndexes);
    }

    public boolean containsLocation(UUID locationId) {
        return indexes.containsKey(locationId);
    }

    public TravelCost cost(UUID originId, UUID destinationId) {
        TravelCost cost = costOrNull(originId, destinationId);
        if (cost == null) {
            throw new IllegalArgumentException("No travel cost from " + originId + " to " + destinationId);
        }
        return cost;
    }

    public TravelCost costOrNull(UUID originId, UUID destinationId) {
        return costs[indexOf(originId)][indexOf(destinationId)];
    }

    private int indexOf(UUID locationId) {
        Integer index = indexes.get(Objects.requireNonNull(locationId, "Location ID is required"));
        if (index == null) {
            throw new IllegalArgumentException("Location is missing from the travel matrix: " + locationId);
        }
        return index;
    }
}
