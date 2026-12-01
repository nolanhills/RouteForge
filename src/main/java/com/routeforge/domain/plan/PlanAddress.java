package com.routeforge.domain.plan;

import java.text.Normalizer;
import java.util.Locale;

/** Address text and optional, already supplied geographical information. */
public record PlanAddress(String address, Double latitude, Double longitude, String provider, String providerLocationId) {
    public PlanAddress {
        address = requiredText(address, "Address", 500);
        provider = optionalText(provider, "Provider", 100);
        providerLocationId = optionalText(providerLocationId, "Provider location ID", 255);
        if ((latitude == null) != (longitude == null) || (latitude != null &&
                (!Double.isFinite(latitude) || Math.abs(latitude) > 90 ||
                 !Double.isFinite(longitude) || Math.abs(longitude) > 180))) {
            throw new IllegalArgumentException("Supply valid latitude and longitude together");
        }
        if ((provider == null) != (providerLocationId == null) || (provider != null && latitude == null)) {
            throw new IllegalArgumentException("Provider and provider location ID require each other and coordinates");
        }
    }

    String normalizedAddress() {
        return Normalizer.normalize(address, Normalizer.Form.NFKC)
                .replaceAll("(?U)\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    public static String requiredText(String value, String field, int maximum) {
        String normalized = optionalText(value, field, maximum);
        if (normalized == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        return normalized;
    }

    static String optionalText(String value, String field, int maximum) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.strip();
        if (normalized.length() > maximum) {
            throw new IllegalArgumentException(field + " must be at most " + maximum + " characters");
        }
        return normalized;
    }
}
