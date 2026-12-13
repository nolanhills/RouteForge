package com.routeforge.provider.openrouteservice;

import com.routeforge.provider.GeoPoint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PeliasQueryTest {
    private static final GeoPoint JOHNSTOWN = new GeoPoint(40.3267, -78.9220);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String LUZERNE = """
            {"housenumber":"700","street":"Luzerne Street","locality":"Johnstown","region_a":"PA",
             "postalcode":"15905","country_a":"USA","match_type":"exact","accuracy":"point"}
            """;

    @ParameterizedTest
    @ValueSource(strings = {"700 Luzerne St, Johnstown, PA 15905", "700 Luzerne St Johnstown PA 15905",
            "700 Luzerne Street, Johnstown PA 15905", "700 Luzerne Street, Johnstown, Pennsylvania, 15905"})
    void preservesTheCompleteNumberedAddressForStructuredFallback(String text) {
        var query = new PeliasQuery(text);
        assertTrue(query.addressSearch());
        assertEquals(Map.of("address", "700 Luzerne Street", "locality", "Johnstown", "region", "PA", "postalcode", "15905"),
                query.structuredParameters());
        assertEquals("exact", match(query, LUZERNE, false).quality());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1600 Pennsylvania Ave NW, Washington, DC",
            "1600 Pennsylvania Ave N.W. Washington DC 20500",
            "1600 Pennsylvania Avenue Northwest, Washington, DC 20500"})
    void keepsPostdirectionalsWhenNormalizingAndMatchingNumberedAddresses(String text) {
        var query = new PeliasQuery(text);
        assertEquals("1600 Pennsylvania Avenue NW", query.structuredParameters().get("address"));
        assertEquals("Washington", query.structuredParameters().get("locality"));
        String properties = """
                {"housenumber":"1600","street":"Pennsylvania Avenue NW","locality":"Washington",
                 "region_a":"DC","postalcode":"20500","match_type":"exact","accuracy":"point"}
                """;
        assertEquals("exact", match(query, properties, false).quality());
        assertNull(match(query, properties.replace(" NW", " SW"), false));
    }

    @Test
    void keepsALabelOnlyAddressButDistinguishesItsQuality() {
        var query = new PeliasQuery("700 Luzerne Street, Johnstown, PA");
        assertEquals("unverified", match(query, """
                {"label":"700 Luzerne St, Johnstown, PA, USA"}
                """, false).quality());
        assertEquals("approximate", match(query, LUZERNE.replace("\"exact\"", "\"interpolated\""), false).quality());
        assertNull(match(query, """
                {"label":"Luzerne Street, Johnstown, PA, USA","accuracy":"centroid","match_type":"fallback"}
                """, false));
    }

    @Test
    void rejectsWrongHouseStreetCityRegionAndPostalCode() {
        var query = new PeliasQuery("700 Luzerne St, Johnstown, PA 15905");
        assertNull(match(query, LUZERNE.replace("700", "701"), false));
        assertNull(match(query, LUZERNE.replace("Street", "Avenue"), false));
        assertNull(match(query, LUZERNE.replace("Johnstown", "Exeter"), false));
        assertNull(match(query, LUZERNE.replace("PA", "NY"), false));
        assertNull(match(query, LUZERNE.replace("15905", "15906"), false));
        assertEquals("unverified", match(query, LUZERNE.replace("\"postalcode\":\"15905\",", ""), false).quality());
    }

    @Test
    void keepsTheLocalAdminAliasAndUsesAnExplicitZipToVerifyIt() {
        String properties = """
                {"label":"248 Main Street, Cambria City, PA, USA","housenumber":"248","street":"Main Street",
                 "locality":"Cambria City","localadmin":"Johnstown","region_a":"PA","postalcode":"15901",
                 "match_type":"exact","accuracy":"point","confidence":1}
                """;
        assertEquals("unverified", match(new PeliasQuery("248 Main Street, Johnstown, PA"), properties, false).quality());
        assertEquals("exact", match(new PeliasQuery("248 Main Street, Johnstown, PA 15901"), properties, false).quality());
    }

    @Test
    void treatsAnUnreportedZipExtensionAsUnverifiedAndRejectsAKnownConflict() {
        var query = new PeliasQuery("700 Luzerne St, Johnstown, PA 15905-1234");
        assertEquals("15905-1234", query.structuredParameters().get("postalcode"));
        assertEquals("unverified", match(query, LUZERNE, false).quality());
        assertNull(match(query, LUZERNE.replace("15905", "15905-9876"), false));
        assertEquals("exact", match(query, LUZERNE.replace("15905", "15905-1234"), false).quality());
    }

    @Test
    void rejectsTheReportedCollegeStreetResultsAndAcceptsTheNamedVenue() {
        var query = new PeliasQuery("Pennsylvania Highlands Community College");
        assertFalse(query.addressSearch());
        assertNull(match(query, """
                {"name":"Highlands","label":"11 Highlands, England, United Kingdom","confidence":0.95}
                """, false));
        assertNull(match(query, """
                {"name":"Highlands","label":"Highlands, England, United Kingdom","confidence":0.95}
                """, true));
        assertNotNull(match(query, """
                {"name":"Pennsylvania Highlands Community College","locality":"Richland Township","state_a":"PA",
                 "country_a":"USA","match_type":"fallback","confidence":0.8}
                """, true));
        assertNotNull(match(query, """
                {"name":"Penn Highlands Community College - Ebensburg Campus","locality":"Ebensburg","region_a":"PA"}
                """, true));
    }

    @Test
    void ranksNearbyBranchesAndHonorsAnExplicitInternationalQualifier() {
        JsonNode us = JSON.readTree("""
                {"name":"Walmart Supercenter","locality":"Johnstown","region_a":"PA","country_a":"USA","confidence":0.85}
                """);
        JsonNode canada = JSON.readTree("""
                {"name":"Walmart Supercenter","locality":"London","region":"Ontario","country_a":"CAN","confidence":0.95}
                """);
        var london = new GeoPoint(42.98, -81.26);
        var general = new PeliasQuery("Walmart");
        assertTrue(general.assess(us, true, JOHNSTOWN, JOHNSTOWN).score() > general.assess(canada, true, london, JOHNSTOWN).score());
        var qualified = new PeliasQuery("Walmart, London, Ontario, Canada");
        assertNull(qualified.assess(us, true, JOHNSTOWN, JOHNSTOWN));
        assertNotNull(qualified.assess(canada, true, london, JOHNSTOWN));
    }

    @Test
    void givesGeographicPreferenceToComparableOneWordBrandMatches() {
        var query = new PeliasQuery("Walmart");
        var regional = query.assess(JSON.readTree("""
                {"name":"Walmart Supercenter","locality":"Harrisburg","region_a":"PA","country_a":"USA","confidence":0.85}
                """), true, new GeoPoint(40.27, -76.88), JOHNSTOWN);
        var distant = query.assess(JSON.readTree("""
                {"name":"Walmart","locality":"Abbotsford","region_a":"BC","country_a":"CAN","confidence":0.95}
                """), true, new GeoPoint(49.05, -122.33), JOHNSTOWN);
        assertTrue(regional.score() > distant.score());
    }

    @Test
    void preservesInternationalAddressIntentWithoutUsStructuredParsing() {
        var query = new PeliasQuery("10 Downing Street, London, United Kingdom");
        assertTrue(query.addressSearch());
        assertTrue(query.structuredParameters().isEmpty());
        assertEquals("exact", match(query, """
                {"label":"10 Downing Street, Westminster, London, United Kingdom","housenumber":"10",
                 "street":"Downing Street","locality":"London","country_a":"GBR","match_type":"exact","accuracy":"point"}
                """, false).quality());
        assertTrue(new PeliasQuery("Unter den Linden 77, Berlin, Deutschland").addressSearch());
    }

    @Test
    void expandsOnlyTheNumberedStreetSuffixInAnUnstructuredFallback() {
        assertEquals("700 Luzerne Street, Johnstown", new PeliasQuery("700 Luzerne St, Johnstown").fallbackText());
        assertNull(new PeliasQuery("700 Luzerne Street, Johnstown").fallbackText());
        assertNull(new PeliasQuery("Johnstown City Hall").fallbackText());
    }

    private static PeliasQuery.MatchAssessment match(PeliasQuery query, String properties, boolean venue) {
        return query.assess(JSON.readTree(properties), venue, JOHNSTOWN, JOHNSTOWN);
    }
}
