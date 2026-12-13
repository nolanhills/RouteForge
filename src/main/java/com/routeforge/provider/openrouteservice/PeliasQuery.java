package com.routeforge.provider.openrouteservice;

import com.routeforge.provider.GeoPoint;
import com.routeforge.provider.SearchArea;
import tools.jackson.databind.JsonNode;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Interprets the typed query and evaluates the evidence in Pelias forward-geocoding results. */
final class PeliasQuery {
    private static final String HOUSE = "\\d+[a-z]?(?:[-/]\\d+[a-z]?)?";
    private static final String ZIP = "\\d{5}(?:-\\d{4})?";
    private static final Pattern NUMBER_FIRST = Pattern.compile("^(" + HOUSE + ")\\h+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER_LAST = Pattern.compile("^(.+?)\\h+(" + HOUSE + ")$", Pattern.CASE_INSENSITIVE);
    private static final Pattern US_REGION = Pattern.compile("^([a-z]{2}|pennsylvania)(?:\\h+(" + ZIP + "))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WITH_REGION = Pattern.compile("^(.+?)\\h+([a-z]{2}|pennsylvania)(?:\\h+(" + ZIP + "))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ZIP_CODE = Pattern.compile("(?<![\\p{L}\\d])" + ZIP + "(?![\\p{L}\\d])");
    private static final Set<String> STATE_CODES = Set.of("al", "ak", "az", "ar", "ca", "co", "ct", "de", "dc", "fl",
            "ga", "hi", "id", "il", "in", "ia", "ks", "ky", "la", "me", "md", "ma", "mi", "mn", "ms", "mo", "mt",
            "ne", "nv", "nh", "nj", "nm", "ny", "nc", "nd", "oh", "ok", "or", "pa", "ri", "sc", "sd", "tn", "tx",
            "ut", "vt", "va", "wa", "wv", "wi", "wy");
    private static final Set<String> CONNECTORS = Set.of("a", "and", "at", "de", "for", "in", "of", "the");
    private static final Map<String, String> STREET_SUFFIXES = Map.ofEntries(
            Map.entry("st", "street"), Map.entry("rd", "road"), Map.entry("ave", "avenue"),
            Map.entry("blvd", "boulevard"), Map.entry("dr", "drive"), Map.entry("ln", "lane"),
            Map.entry("ct", "court"), Map.entry("pl", "place"), Map.entry("pkwy", "parkway"),
            Map.entry("hwy", "highway"), Map.entry("ter", "terrace"), Map.entry("cir", "circle"),
            Map.entry("trl", "trail"), Map.entry("sq", "square"));
    private static final String STREET_SUFFIX = String.join("|", STREET_SUFFIXES.keySet())
            + "|" + String.join("|", STREET_SUFFIXES.values());
    private static final String DIRECTION = "[ns]\\.?[ew]\\.?|[nsew]\\.?|north(?:east|west)?|south(?:east|west)?|east|west";
    private static final Pattern STREET_END = Pattern.compile("^(.+?)\\h+(" + STREET_SUFFIX
            + ")\\.?(?:\\h+(" + DIRECTION + "))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNPUNCTUATED = Pattern.compile("^(" + HOUSE + "\\h+.+?\\h+(?:" + STREET_SUFFIX
            + ")\\.?(?:\\h+(?:" + DIRECTION + "))?)\\h+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final List<String> GEOGRAPHY_FIELDS = List.of("locality", "localadmin", "borough", "neighbourhood",
            "county", "region", "region_a", "macroregion", "macroregion_a", "country", "country_a", "postalcode");

    private final List<String> queryParts;
    private final StreetAddress address;
    private final Map<String, String> structured;

    PeliasQuery(String text) {
        queryParts = queryParts(text);
        address = queryParts.isEmpty() ? null : numberedAddress(queryParts.getFirst(), queryParts.size() > 1);
        structured = structuredAddress();
    }

    boolean addressSearch() {
        return address != null;
    }

    Map<String, String> structuredParameters() {
        return structured;
    }

    String fallbackText() {
        if (address == null || !address.numberFirst()) {
            return null;
        }
        String street = expandSuffix(address.street());
        if (street.equals(address.street())) {
            return null;
        }
        String first = address.houseNumber() + " " + street;
        return queryParts.size() == 1 ? first : first + ", " + String.join(", ", queryParts.subList(1, queryParts.size()));
    }

    MatchAssessment assess(JsonNode properties, boolean venue, GeoPoint point, GeoPoint focus) {
        List<String> label = parts(field(properties, "label"));
        List<String> labelDetails = label.isEmpty() ? List.of() : label.subList(1, label.size());
        String geo = geographicKey(String.join(" ", labelDetails) + " " + String.join(" ", GEOGRAPHY_FIELDS.stream()
                .map(key -> field(properties, key)).toList()));
        double confidence = properties.path("confidence").asDouble(0);
        confidence = Double.isFinite(confidence) ? Math.clamp(confidence, 0, 1) : 0;
        double meters = new SearchArea(focus, null).straightLineDistanceMeters(point);
        double preference = 5 * confidence + 22 / (1 + meters / 50_000);
        return address == null ? assessPlace(properties, venue, label, geo, preference)
                : assessAddress(properties, venue, label, geo, preference);
    }

    private MatchAssessment assessPlace(JsonNode properties, boolean venue, List<String> label, String geo, double preference) {
        if (!venue || queryParts.isEmpty()) {
            return null;
        }
        String name = field(properties, "name");
        if (name.isEmpty() && !label.isEmpty()) {
            name = label.getFirst();
        }
        List<String> subject = nameWords(queryParts.getFirst());
        List<String> result = nameWords(name);
        if (subject.isEmpty() || result.isEmpty()
                || queryParts.subList(1, queryParts.size()).stream().anyMatch(part -> !geographicMatch(geo, part))) {
            return null;
        }
        boolean completeName = String.join("", subject).equals(String.join("", result));
        long nameOverlap = subject.stream().distinct().filter(result::contains).count();
        if (!completeName && (nameOverlap == 0 || subject.stream()
                .anyMatch(word -> !result.contains(word) && !containsPhrase(geo, geographicKey(word))))) {
            return null;
        }
        // A branch often adds a descriptor to a one-word brand name.
        boolean branchName = subject.size() == 1 && result.getFirst().equals(subject.getFirst());
        double textScore = completeName ? 100 : branchName ? 99 : 85 + 10.0 * nameOverlap / subject.stream().distinct().count();
        return new MatchAssessment(null, textScore + preference);
    }

    private MatchAssessment assessAddress(JsonNode properties, boolean venue, List<String> label, String geo, double preference) {
        StreetAddress result = providerAddress(properties, venue, label);
        if (result == null || !address.houseNumber().equalsIgnoreCase(result.houseNumber())) {
            // A numbered business name can also look like a street address.
            String venueName = field(properties, "name");
            return venue && key(queryParts.getFirst()).equals(key(venueName))
                    ? assessPlace(properties, true, label, geo, preference) : null;
        }
        String requestedStreet = streetKey(address.street());
        String resultStreet = streetKey(result.street());
        String extraQualifier = "";
        if (!requestedStreet.equals(resultStreet)) {
            if (queryParts.size() != 1 || !requestedStreet.startsWith(resultStreet + " ")) {
                return null;
            }
            // An unpunctuated query can continue with city/region after its street name.
            extraQualifier = requestedStreet.substring(resultStreet.length() + 1);
        }

        boolean geographicEvidence;
        if (structured.isEmpty()) {
            geographicEvidence = geographicMatch(geo, extraQualifier)
                    && queryParts.subList(1, queryParts.size()).stream().allMatch(part -> geographicMatch(geo, part));
            if (!geographicEvidence && !geo.isEmpty()) {
                return null;
            }
        } else {
            String region = geographicKey(structured.get("region"));
            String locality = geographicKey(structured.get("locality"));
            String postal = structured.getOrDefault("postalcode", "");
            String actualZip = field(properties, "postalcode");
            if (actualZip.isEmpty()) {
                var zip = ZIP_CODE.matcher(String.join(" ", label.subList(Math.min(1, label.size()), label.size())));
                actualZip = zip.find() ? zip.group() : "";
            }
            boolean regionMatches = containsPhrase(geo, region);
            boolean localityMatches = containsPhrase(geo, locality);
            String primaryLocality = geographicKey(field(properties, "locality"));
            boolean primaryLocalityMatches = containsPhrase(primaryLocality, locality);
            if (primaryLocalityMatches) {
                preference += 2;
            }
            boolean postalMatches = postal.isEmpty() || actualZip.equals(postal) || actualZip.startsWith(postal + "-");
            boolean postalConflicts = !postalMatches && !actualZip.isEmpty() && !postal.startsWith(actualZip + "-");
            String country = geographicKey(structured.getOrDefault("country", ""));
            boolean countryMatches = containsPhrase(geo, country);
            if ((!regionMatches && (!field(properties, "region").isEmpty() || !field(properties, "region_a").isEmpty()))
                    || (!localityMatches && (!field(properties, "locality").isEmpty()
                            || !field(properties, "localadmin").isEmpty() || label.size() >= 3))
                    || postalConflicts || (!countryMatches && !field(properties, "country").isEmpty())
                    || (!regionMatches && !geo.isEmpty() && !localityMatches)) {
                return null;
            }
            boolean localityVerified = localityMatches
                    && (primaryLocality.isEmpty() || primaryLocalityMatches || (!postal.isEmpty() && postalMatches));
            geographicEvidence = regionMatches && localityVerified && postalMatches && countryMatches;
        }

        String matchType = field(properties, "match_type");
        String accuracy = field(properties, "accuracy");
        if ("interpolated".equals(matchType) || "centroid".equals(accuracy)) {
            return new MatchAssessment("approximate", 65 + preference);
        }
        if (geographicEvidence && !"fallback".equals(matchType) && ("exact".equals(matchType) || "point".equals(accuracy))) {
            return new MatchAssessment("exact", 125 + preference);
        }
        return new MatchAssessment("unverified", 95 + preference);
    }

    private Map<String, String> structuredAddress() {
        if (address == null || !address.numberFirst() || queryParts.size() < 2 || queryParts.size() > 5) {
            return Map.of();
        }
        String locality = queryParts.get(1);
        String regionAndPostal = queryParts.size() > 2 ? queryParts.get(2) : "";
        if (regionAndPostal.isEmpty()) {
            var split = WITH_REGION.matcher(locality);
            if (!split.matches()) {
                return Map.of();
            }
            locality = split.group(1);
            regionAndPostal = split.group(2) + (split.group(3) == null ? "" : " " + split.group(3));
        }
        var regionMatch = US_REGION.matcher(regionAndPostal);
        if (!regionMatch.matches()) {
            return Map.of();
        }
        String region = geographicKey(regionMatch.group(1));
        if (!STATE_CODES.contains(region)) {
            return Map.of();
        }
        String postal = regionMatch.group(2);
        String country = "";
        for (int i = 3; i < queryParts.size(); i++) {
            String part = queryParts.get(i);
            if (postal == null && ZIP_CODE.matcher(part).matches() && country.isEmpty()) {
                postal = part;
            } else if (country.isEmpty() && "usa".equals(geographicKey(part))) {
                country = "USA";
            } else {
                return Map.of();
            }
        }
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("address", address.houseNumber() + " " + expandSuffix(address.street()));
        parameters.put("locality", locality);
        parameters.put("region", region.toUpperCase(Locale.ROOT));
        if (postal != null) {
            parameters.put("postalcode", postal);
        }
        if (!country.isEmpty()) {
            parameters.put("country", country);
        }
        return Collections.unmodifiableMap(parameters);
    }

    private static StreetAddress providerAddress(JsonNode properties, boolean venue, List<String> label) {
        String houseNumber = field(properties, "housenumber");
        String street = field(properties, "street");
        if (!houseNumber.isEmpty() && !street.isEmpty()) {
            return new StreetAddress(houseNumber, street, true);
        }
        if (venue) {
            return null;
        }
        var fromName = numberedAddress(field(properties, "name"), true);
        var fromLabel = label.isEmpty() ? null : numberedAddress(label.getFirst(), true);
        StreetAddress parsed = fromName == null ? fromLabel : fromName;
        if (parsed == null) {
            return null;
        }
        return new StreetAddress(houseNumber.isEmpty() ? parsed.houseNumber() : houseNumber,
                street.isEmpty() ? parsed.street() : street, parsed.numberFirst());
    }

    private static StreetAddress numberedAddress(String line, boolean allowNumberLast) {
        var leading = NUMBER_FIRST.matcher(line);
        if (leading.matches()) {
            return new StreetAddress(leading.group(1), leading.group(2), true);
        }
        var trailing = NUMBER_LAST.matcher(line);
        if (allowNumberLast && trailing.matches()) {
            return new StreetAddress(trailing.group(2), trailing.group(1), false);
        }
        return null;
    }

    private static boolean geographicMatch(String geo, String text) {
        return Arrays.stream(geographicKey(text).split(" ")).allMatch(word -> containsPhrase(geo, word));
    }

    private static String geographicKey(String text) {
        return key(text).replaceAll("\\b(?:united states(?: of america)?|u s a|u s|us)\\b", "usa")
                .replaceAll("\\b(?:united kingdom|great britain|gbr|gb|u k)\\b", "uk")
                .replaceAll("\\b(?:canada|can)\\b", "canada")
                .replaceAll("\\bpennsylvania\\b", "pa");
    }

    private static boolean containsPhrase(String text, String phrase) {
        return phrase.isEmpty() || (" " + text + " ").contains(" " + phrase + " ");
    }

    private static List<String> parts(String text) {
        return Arrays.stream(text.split(",")).map(String::strip).filter(part -> !part.isEmpty()).toList();
    }

    private static List<String> queryParts(String text) {
        List<String> explicit = parts(text);
        if (explicit.size() == 1) {
            var unpunctuated = UNPUNCTUATED.matcher(text.strip());
            if (unpunctuated.matches()) {
                var place = WITH_REGION.matcher(unpunctuated.group(2));
                if (place.matches() && STATE_CODES.contains(geographicKey(place.group(2)))) {
                    return List.of(unpunctuated.group(1), unpunctuated.group(2));
                }
            }
        }
        return explicit;
    }

    private static List<String> nameWords(String text) {
        return Arrays.stream(key(text).split(" ")).filter(word -> !word.isEmpty() && !CONNECTORS.contains(word))
                .map(word -> word.equals("penn") ? "pennsylvania" : word).toList();
    }

    private static String streetKey(String text) {
        return key(expandSuffix(text));
    }

    private static String expandSuffix(String text) {
        var ending = STREET_END.matcher(text);
        if (!ending.matches()) {
            return text;
        }
        String suffix = ending.group(2);
        String expanded = STREET_SUFFIXES.get(suffix.toLowerCase(Locale.ROOT));
        if (expanded != null) {
            suffix = Character.toUpperCase(expanded.charAt(0)) + expanded.substring(1);
        }
        String direction = ending.group(3);
        return ending.group(1) + " " + suffix + (direction == null ? "" : " " + abbreviatedDirection(direction));
    }

    private static String abbreviatedDirection(String direction) {
        String normalized = direction.replace(".", "").toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "NORTH" -> "N";
            case "SOUTH" -> "S";
            case "EAST" -> "E";
            case "WEST" -> "W";
            case "NORTHEAST" -> "NE";
            case "NORTHWEST" -> "NW";
            case "SOUTHEAST" -> "SE";
            case "SOUTHWEST" -> "SW";
            default -> normalized;
        };
    }

    private static String key(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT)
                .replaceAll("\\p{M}+|['’]", "").replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    private static String field(JsonNode properties, String key) {
        JsonNode value = properties.path(key);
        return value.isNumber() ? value.toString() : value.stringValue("").strip();
    }

    record MatchAssessment(String quality, double score) {}

    private record StreetAddress(String houseNumber, String street, boolean numberFirst) {}
}
