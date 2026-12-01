package com.routeforge.web.controller;

import com.routeforge.application.planning.PlanService;
import com.routeforge.web.dto.OptimizationRequest;
import com.routeforge.web.dto.PlanRequest;
import com.routeforge.web.dto.PlanResponse;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/plans")
public class PlanController {
    private final PlanService plans;

    public PlanController(PlanService plans) {
        this.plans = plans;
    }

    @GetMapping
    public List<PlanResponse> list() {
        return plans.list().stream().map(PlanResponse::from).toList();
    }

    @PostMapping
    public ResponseEntity<PlanResponse> create(@Valid @RequestBody PlanRequest request) {
        PlanResponse plan = PlanResponse.from(plans.create(request.toDomain()));
        return ResponseEntity.created(URI.create("/api/plans/" + plan.id())).body(plan);
    }

    @GetMapping("/{id}")
    public PlanResponse get(@PathVariable UUID id) {
        return PlanResponse.from(plans.get(id));
    }

    @PutMapping("/{id}")
    public PlanResponse update(@PathVariable UUID id, @Valid @RequestBody PlanRequest request) {
        return PlanResponse.from(plans.update(id, request.toDomain()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        plans.delete(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/optimization")
    public PlanResponse optimize(@PathVariable UUID id, @Valid @RequestBody OptimizationRequest request) {
        return PlanResponse.from(plans.optimize(id, request.routingRevision(), request.toMatrix(),
                request.matrixSource(), request.matrixRetrievedAt()));
    }
}
