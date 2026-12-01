package com.routeforge.web.error;

import com.routeforge.application.planning.PlanFailure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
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
            case UNREADABLE_PLAN -> {
                LOG.error("Unable to read saved plan", failure);
                yield problem(HttpStatus.INTERNAL_SERVER_ERROR, "unreadable_plan", failure.getMessage());
            }
        };
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidFields(MethodArgumentNotValidException failure) {
        ProblemDetail response = problem(HttpStatus.BAD_REQUEST, "invalid_fields", "Check the highlighted plan fields.");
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
    ProblemDetail invalidId() {
        return problem(HttpStatus.BAD_REQUEST, "invalid_id", "Use a valid plan UUID in the URL.");
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        ProblemDetail response = ProblemDetail.forStatusAndDetail(status, detail);
        response.setProperty("code", code);
        return response;
    }
}
