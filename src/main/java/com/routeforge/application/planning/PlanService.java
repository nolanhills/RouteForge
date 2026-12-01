package com.routeforge.application.planning;

import com.routeforge.domain.plan.PlanAddress;
import com.routeforge.domain.plan.PlanContent;
import com.routeforge.domain.routing.TravelMatrix;
import com.routeforge.optimization.OptimizationResult;
import com.routeforge.optimization.RouteOptimizer;
import com.routeforge.persistence.entity.PlanEntity;
import com.routeforge.persistence.repository.PlanRepository;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PlanService {
    private final PlanRepository plans;
    private final AddressConfirmationService addresses;
    private final RouteOptimizer optimizer = new RouteOptimizer();

    public PlanService(PlanRepository plans, AddressConfirmationService addresses) {
        this.plans = plans;
        this.addresses = addresses;
    }

    public List<SavedPlan> list() {
        return plans.findAll(Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.asc("id"))).stream()
                .map(this::readPlan)
                .toList();
    }

    public SavedPlan get(UUID id) {
        return readPlan(plans.findById(id).orElseThrow(() -> notFound(id)));
    }

    @Transactional
    public SavedPlan create(PlanContent content) {
        addresses.requireNewLocationsConfirmed(content, null);
        return plans.save(new PlanEntity(content, now())).toDomain();
    }

    @Transactional
    public SavedPlan update(UUID id, PlanContent content) {
        PlanEntity entity = getForUpdate(id);
        SavedPlan previous = readPlan(entity);
        addresses.requireNewLocationsConfirmed(content, previous.content());
        entity.update(content, now());
        return entity.toDomain();
    }

    @Transactional
    public void delete(UUID id) {
        plans.delete(getForUpdate(id));
    }

    @Transactional
    public SavedPlan optimize(UUID id, long routingRevision, TravelMatrix matrix,
                              String matrixSource, Instant matrixRetrievedAt) {
        PlanEntity entity = getForUpdate(id);
        SavedPlan plan = readPlan(entity);
        checkRoutingRevision(plan, routingRevision);
        return saveEstimate(entity, plan, calculate(plan, matrix), matrixSource, matrixRetrievedAt);
    }

    OptimizationResult calculate(SavedPlan plan, TravelMatrix matrix) {
        Objects.requireNonNull(matrix, "Travel matrix is required");
        PlanContent content = plan.content();
        try {
            return optimizer.optimize(plan.depotId(), content.stops().stream().map(PlanContent.Stop::id).toList(),
                    content.drivers().stream().map(PlanContent.Driver::id).toList(), matrix);
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("Travel estimates are too large to calculate", error);
        }
    }

    @Transactional
    public SavedPlan savePreparedOptimization(UUID id, long routingRevision, OptimizationResult result,
                                             String matrixSource, Instant matrixRetrievedAt) {
        PlanEntity entity = getForUpdate(id);
        SavedPlan plan = readPlan(entity);
        checkRoutingRevision(plan, routingRevision);
        return saveEstimate(entity, plan, result, matrixSource, matrixRetrievedAt);
    }

    static void checkRoutingRevision(SavedPlan plan, long expectedRevision) {
        if (expectedRevision != plan.routingRevision()) {
            throw new PlanFailure(PlanFailure.Kind.STALE_MATRIX,
                    "Routing inputs changed. Reload the plan and optimize the current addresses and drivers.");
        }
    }

    private SavedPlan saveEstimate(PlanEntity entity, SavedPlan plan, OptimizationResult result,
                                   String matrixSource, Instant matrixRetrievedAt) {
        String source = PlanAddress.requiredText(matrixSource, "Matrix source", 120);
        Instant retrievedAt = matrixRetrievedAt == null ? null : matrixRetrievedAt.truncatedTo(ChronoUnit.MILLIS);
        Instant calculatedAt = now();
        if (plan.optimization() != null && !calculatedAt.isAfter(plan.optimization().calculatedAt())) {
            calculatedAt = plan.optimization().calculatedAt().plusMillis(1);
        }
        try {
            entity.saveOptimization(new SavedPlan.Estimate(source, retrievedAt, calculatedAt, result));
        } catch (ArithmeticException error) {
            throw new IllegalArgumentException("Travel estimates are too large to save", error);
        }
        return entity.toDomain();
    }

    private PlanEntity getForUpdate(UUID id) {
        return plans.findForUpdate(id).orElseThrow(() -> notFound(id));
    }

    private SavedPlan readPlan(PlanEntity plan) {
        try {
            return plan.toDomain();
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException error) {
            throw new PlanFailure(PlanFailure.Kind.UNREADABLE_PLAN,
                    "A saved plan contains invalid data and could not be read.", error);
        }
    }

    private static PlanFailure notFound(UUID id) {
        return new PlanFailure(PlanFailure.Kind.NOT_FOUND, "Delivery plan " + id + " was not found.");
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }
}
