package com.routeforge.web.controller;

import com.routeforge.application.planning.AddressConfirmationService;
import com.routeforge.provider.GeographyProvider;
import com.routeforge.web.dto.PlanRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/geography")
public class GeographyController {
    private final GeographyProvider provider;
    private final AddressConfirmationService addresses;

    public GeographyController(GeographyProvider provider, AddressConfirmationService addresses) {
        this.provider = provider;
        this.addresses = addresses;
    }

    @GetMapping("/status")
    public GeographyStatus status() {
        return new GeographyStatus(provider.configured(), provider.name(), provider.attribution());
    }

    @GetMapping("/addresses")
    public List<CandidateResponse> addresses(@RequestParam("q") String query) {
        return addresses.search(query).stream()
                .map(candidate -> new CandidateResponse(candidate.candidateId(), PlanRequest.Address.from(candidate.location())))
                .toList();
    }

    @PostMapping("/confirm")
    public PlanRequest.Address confirm(@Valid @RequestBody ConfirmationRequest request) {
        return PlanRequest.Address.from(addresses.confirm(request.candidateId()));
    }

    public record GeographyStatus(boolean configured, String provider, String attribution) {}

    public record CandidateResponse(UUID candidateId, PlanRequest.Address location) {}

    public record ConfirmationRequest(@NotNull UUID candidateId) {}
}
