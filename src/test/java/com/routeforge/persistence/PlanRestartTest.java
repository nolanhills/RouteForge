package com.routeforge.persistence;

import com.routeforge.RouteForgeApplication;
import com.routeforge.application.planning.PlanFailure;
import com.routeforge.application.planning.PlanService;
import com.routeforge.application.planning.SavedPlan;
import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.domain.routing.TravelCost;
import com.routeforge.domain.routing.TravelMatrix;
import com.routeforge.persistence.repository.PlanRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class PlanRestartTest {
    @TempDir
    Path databaseDirectory;

    @Test
    void restoresPlanAndBothRouteSetsAfterClosingAndReopeningH2() {
        Path database = databaseDirectory.resolve("restart");
        SavedPlan saved;

        try (var first = start(database)) {
            PlanService plans = first.getBean(PlanService.class);
            SavedPlan plan = plans.create(planContent());
            TravelMatrix matrix = matrixFor(plan);
            Instant retrieved = Instant.parse("2026-12-01T15:59:00.123Z");
            plans.optimize(plan.id(), 0, matrix, "first test fixture", retrieved);
            saved = plans.optimize(plan.id(), 0, matrix, "restart test fixture", retrieved);
            assertEquals(1, count(first.getBean(JdbcTemplate.class), "saved_optimizations"));
        }
        assertTrue(Files.isRegularFile(databaseDirectory.resolve("restart.mv.db")));

        try (var second = start(database)) {
            PlanService plans = second.getBean(PlanService.class);
            PlanRepository repository = second.getBean(PlanRepository.class);
            JdbcTemplate jdbc = second.getBean(JdbcTemplate.class);
            var readTransaction = new TransactionTemplate(second.getBean(PlatformTransactionManager.class));
            SavedPlan reloaded = readTransaction.execute(status -> repository.findById(saved.id()).orElseThrow().toDomain());
            assertEquals(saved, reloaded);
            assertEquals(saved, plans.get(saved.id()));
            assertEquals(List.of("Zeta Lane", "Alpha Lane", "Cedar Lane"),
                    reloaded.content().stops().stream().map(stop -> stop.location().address()).toList());
            assertEquals("depot-fixture", reloaded.content().depot().providerLocationId());
            assertEquals(Instant.parse("2026-12-01T15:59:00.123Z"), reloaded.optimization().matrixRetrievedAt());
            assertTrue(count(jdbc, "saved_route_stops") > 0);

            // A corrupted assignment should fail safely rather than being returned as a current estimate.
            jdbc.update("update saved_driver_routes set driver_id = ?", UUID.randomUUID());
            PlanFailure error = assertThrows(PlanFailure.class, () -> plans.get(saved.id()));
            assertEquals(PlanFailure.Kind.UNREADABLE_PLAN, error.kind());

            plans.delete(saved.id());
            assertFalse(repository.existsById(saved.id()));
            for (String table : List.of("plan_depots", "plan_drivers", "plan_stops", "saved_optimizations",
                    "saved_driver_routes", "saved_route_stops")) {
                assertEquals(0, count(jdbc, table), table);
            }
        }
    }

    @Test
    void rejectsDifferentAddressTextThatResolvesToTheSameProviderDestination() {
        var samePlace = new PlanAddress("A different spelling", 42.4, -71.2, "fixture", "stop-a");
        var original = new PlanAddress("A unique spelling", 42.4, -71.2, "FIXTURE", "stop-a");
        PlanContent plan = planContent();
        assertThrows(IllegalArgumentException.class, () -> new PlanContent(plan.name(), plan.depot(), plan.drivers(),
                List.of(new PlanContent.Stop(null, original, null), new PlanContent.Stop(null, samePlace, null))));
    }

    private static int count(JdbcTemplate jdbc, String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    private static ConfigurableApplicationContext start(Path database) {
        return new SpringApplicationBuilder(RouteForgeApplication.class)
                .web(WebApplicationType.NONE)
                .run("--spring.datasource.url=jdbc:h2:file:" + database.toString().replace('\\', '/'),
                        "--spring.jpa.hibernate.ddl-auto=update", "--spring.main.banner-mode=off",
                        "--logging.level.root=WARN");
    }

    private static PlanContent planContent() {
        var address = new PlanAddress("Depot Avenue", 42.3, -71.1, "fixture", "depot-fixture");
        return new PlanContent("Restart test", address,
                List.of(new PlanContent.Driver(null, "Drew"), new PlanContent.Driver(null, "Sam")),
                List.of(stop("Zeta Lane"), stop("Alpha Lane"), stop("Cedar Lane")));
    }

    private static PlanContent.Stop stop(String address) {
        return new PlanContent.Stop(null, new PlanAddress(address, null, null, null, null), address + " label");
    }

    private static TravelMatrix matrixFor(SavedPlan plan) {
        List<UUID> locations = Stream.concat(Stream.of(plan.depotId()), plan.content().stops().stream()
                .map(PlanContent.Stop::id)).toList();
        int[][] minutes = {{0, 4, 6, 7}, {9, 0, 5, 3}, {6, 2, 0, 8}, {7, 9, 4, 0}};
        TravelCost[][] costs = new TravelCost[minutes.length][minutes.length];
        for (int from = 0; from < minutes.length; from++) {
            for (int to = 0; to < minutes.length; to++) {
                costs[from][to] = new TravelCost(Duration.ofMinutes(minutes[from][to]), minutes[from][to] * 100L);
            }
        }
        return new TravelMatrix(locations, costs);
    }
}
