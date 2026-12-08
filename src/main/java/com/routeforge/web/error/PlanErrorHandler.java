package com.routeforge.web.error;

import com.routeforge.application.dispatch.DispatchFailure;
import com.routeforge.application.planning.PlanFailure;
import com.routeforge.provider.GeographyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.Comparator;
import java.util.Map;

@RestControllerAdvice
public class PlanErrorHandler {
    private static final Logger LOG = LoggerFactory.getLogger(PlanErrorHandler.class);

    @ExceptionHandler(PlanFailure.class)
    ProblemDetail planFailure(PlanFailure failure) {
        return switch (failure.kind()) {
            case NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "plan_not_found", failure.getMessage());
            case STALE_MATRIX -> problem(HttpStatus.CONFLICT, "stale_matrix", failure.getMessage());
            case CANDIDATE_EXPIRED -> problem(HttpStatus.GONE, "candidate_expired", failure.getMessage());
            case OPTIMIZATION_MISSING -> problem(HttpStatus.CONFLICT, "optimization_missing", failure.getMessage());
            case UNREADABLE_PLAN -> {
                LOG.error("Unable to read saved plan", failure);
                yield problem(HttpStatus.INTERNAL_SERVER_ERROR, "unreadable_plan", failure.getMessage());
            }
        };
    }

    @ExceptionHandler(DispatchFailure.class)
    ProblemDetail dispatchFailure(DispatchFailure failure) {
        return switch (failure.kind()) {
            case INVALID_PLAN -> problem(HttpStatus.CONFLICT, "invalid_dispatch_plan", failure.getMessage());
            case INVALID_COMMAND -> problem(HttpStatus.CONFLICT, "invalid_simulation_command", failure.getMessage());
            case NOT_FOUND -> problem(HttpStatus.NOT_FOUND, "simulation_not_found", failure.getMessage());
            case CAPACITY -> problem(HttpStatus.SERVICE_UNAVAILABLE, "simulation_capacity", failure.getMessage());
        };
    }

    @ExceptionHandler(GeographyException.class)
    ProblemDetail geographyFailure(GeographyException failure) {
        return switch (failure.kind()) {
            case NOT_CONFIGURED -> problem(HttpStatus.SERVICE_UNAVAILABLE, "provider_not_configured", failure.getMessage());
            case AUTHENTICATION -> problem(HttpStatus.SERVICE_UNAVAILABLE, "provider_authentication", failure.getMessage());
            case RATE_LIMIT -> problem(HttpStatus.TOO_MANY_REQUESTS, "provider_rate_limit", failure.getMessage());
            case TIMEOUT -> problem(HttpStatus.GATEWAY_TIMEOUT, "provider_timeout", failure.getMessage());
            case UNREACHABLE -> problem(HttpStatus.UNPROCESSABLE_CONTENT, "unreachable_location", failure.getMessage());
            case SERVICE_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, "provider_unavailable", failure.getMessage());
            case INVALID_RESPONSE -> problem(HttpStatus.BAD_GATEWAY, "provider_invalid_response", failure.getMessage());
        };
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidFields(MethodArgumentNotValidException failure) {
        ProblemDetail response = problem(HttpStatus.BAD_REQUEST, "invalid_fields", "Check the highlighted fields.");
        response.setProperty("errors", failure.getBindingResult().getFieldErrors().stream()
                .sorted(Comparator.comparing(error -> error.getField()))
                .map(error -> Map.of("field", error.getField(), "message", error.getDefaultMessage()))
                .toList());
        return response;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail invalidInput(IllegalArgumentException failure) {
        return problem(HttpStatus.BAD_REQUEST, "invalid_input", failure.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail malformedBody() {
        return problem(HttpStatus.BAD_REQUEST, "malformed_json", "Check the JSON body and field types.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail invalidParameter(MethodArgumentTypeMismatchException failure) {
        if ("id".equals(failure.getName())) {
            return problem(HttpStatus.BAD_REQUEST, "invalid_id", "Use a valid plan UUID in the URL.");
        }
        return problem(HttpStatus.BAD_REQUEST, "invalid_parameter", "Check the value of " + failure.getName() + ".");
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ProblemDetail missingParameter(MissingServletRequestParameterException failure) {
        return problem(HttpStatus.BAD_REQUEST, "missing_parameter", "Supply " + failure.getParameterName() + ".");
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail response = ProblemDetail.forStatusAndDetail(status, detail);
        response.setProperty("code", code);
        return response;
    }
}
