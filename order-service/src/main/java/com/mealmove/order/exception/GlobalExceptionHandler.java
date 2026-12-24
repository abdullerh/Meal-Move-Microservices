package com.mealmove.order.exception;

import com.mealmove.order.dto.ApiError;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import lombok.RequiredArgsConstructor;
import com.mealmove.order.service.FeeBandNotFoundException;
import com.mealmove.order.service.ForfeitConfirmationRequiredException;
import com.mealmove.order.service.IdempotencyKeyRequiredException;
import com.mealmove.order.service.IdempotencyKeyReusedException;
import com.mealmove.order.service.IllegalOrderTransitionException;
import com.mealmove.order.service.InvalidFeeBandsException;
import com.mealmove.order.service.NoFeeBandMatchedException;
import com.mealmove.order.service.NotRestaurantStaffException;
import com.mealmove.order.service.OrderNotFoundException;
import com.mealmove.order.service.OrderValidationException;
import com.mealmove.order.service.OutsideDeliveryAreaException;
import com.mealmove.order.service.PricingConflictException;
import com.mealmove.order.service.RestaurantLocationMissingException;
import com.mealmove.order.service.UpstreamUnavailableException;
import com.mealmove.order.service.ZoneClosedException;
import com.mealmove.order.service.ZoneConflictException;
import com.mealmove.order.service.ZoneNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

    private final Tracer tracer;
    @ExceptionHandler(OrderNotFoundException.class)
    ResponseEntity<ApiError> notFound() { return error(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found", null); }
    // Vendor 404s are translated in VendorManagementClient to OrderValidationException so the
    // customer sees a clean "This restaurant doesn't exist" (409) instead of a raw upstream 404.
    @ExceptionHandler(UpstreamUnavailableException.class)
    ResponseEntity<ApiError> upstreamUnavailable(UpstreamUnavailableException ex) {
        log.warn("Vendor-service unreachable: {}", ex.getMessage());
        return error(HttpStatus.SERVICE_UNAVAILABLE, "VENDOR_SERVICE_UNAVAILABLE",
                "Restaurants are temporarily unavailable - please try again shortly", null);
    }
    @ExceptionHandler(IllegalOrderTransitionException.class)
    ResponseEntity<ApiError> invalidTransition(IllegalOrderTransitionException ex) {
        return error(HttpStatus.CONFLICT, "INVALID_ORDER_TRANSITION", ex.getMessage(), null);
    }
    @ExceptionHandler(ForfeitConfirmationRequiredException.class)
    ResponseEntity<ApiError> forfeit(ForfeitConfirmationRequiredException ex) {
        return error(HttpStatus.CONFLICT, "FORFEIT_CONFIRMATION_REQUIRED", ex.getMessage(), null);
    }
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiError> badPathParam(MethodArgumentTypeMismatchException ex) {
        if ("Idempotency-Key".equalsIgnoreCase(ex.getName())) {
            return error(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED",
                    "Idempotency-Key header must be a valid UUID", null);
        }
        return error(HttpStatus.BAD_REQUEST, "BAD_PARAMETER",
                "Invalid value for parameter '" + ex.getName() + "'", null);
    }
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(fieldError.getField(), String.valueOf(fieldError.getDefaultMessage()));
        }
        return error(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Some fields are invalid", fields);
    }
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> handleUnreadable(HttpMessageNotReadableException ex) {
        return error(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST", "Request body is missing or malformed", null);
    }
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> handleAccessDenied(AccessDeniedException ex) {
        return error(HttpStatus.FORBIDDEN, "ACCESS_DENIED", "You do not have permission to do this", null);
    }
    @ExceptionHandler(OptimisticLockingFailureException.class)
    ResponseEntity<ApiError> handleOptimisticLock(OptimisticLockingFailureException ex) {
        return error(HttpStatus.CONFLICT, "CONCURRENT_UPDATE",
                "The record was changed by another request. Please retry.", null);
    }
    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ApiError> missingHeader(MissingRequestHeaderException ex) {
        if ("Idempotency-Key".equalsIgnoreCase(ex.getHeaderName())) {
            return error(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED",
                    "Idempotency-Key header is required", null);
        }
        return error(HttpStatus.BAD_REQUEST, "MISSING_HEADER",
                "Missing required header '" + ex.getHeaderName() + "'", null);
    }
    @ExceptionHandler(IdempotencyKeyRequiredException.class)
    ResponseEntity<ApiError> idempotencyRequired(IdempotencyKeyRequiredException ex) {
        return error(HttpStatus.BAD_REQUEST, "IDEMPOTENCY_KEY_REQUIRED", ex.getMessage(), null);
    }
    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ResponseEntity<ApiError> idempotencyReused(IdempotencyKeyReusedException ex) {
        return error(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED", ex.getMessage(), null);
    }
    @ExceptionHandler(OrderValidationException.class)
    ResponseEntity<ApiError> invalidOrder(OrderValidationException ex) {
        return error(HttpStatus.CONFLICT, "ORDER_VALIDATION_FAILED", ex.getMessage(), null);
    }
    @ExceptionHandler(NotRestaurantStaffException.class)
    ResponseEntity<ApiError> notStaff(NotRestaurantStaffException ex) {
        return error(HttpStatus.FORBIDDEN, "NOT_RESTAURANT_STAFF", ex.getMessage(), null);
    }
    @ExceptionHandler(OutsideDeliveryAreaException.class)
    ResponseEntity<ApiError> outsideDeliveryArea(OutsideDeliveryAreaException ex) {
        return error(HttpStatus.UNPROCESSABLE_ENTITY, "OUTSIDE_DELIVERY_AREA", ex.getMessage(), null);
    }
    @ExceptionHandler(ZoneNotFoundException.class)
    ResponseEntity<ApiError> zoneNotFound(ZoneNotFoundException ex) {
        return error(HttpStatus.NOT_FOUND, "ZONE_NOT_FOUND", ex.getMessage(), null);
    }
    @ExceptionHandler(ZoneConflictException.class)
    ResponseEntity<ApiError> zoneConflict(ZoneConflictException ex) {
        return error(HttpStatus.CONFLICT, "ZONE_CONFLICT", ex.getMessage(), null);
    }
    @ExceptionHandler(ZoneClosedException.class)
    ResponseEntity<ApiError> zoneClosed(ZoneClosedException ex) {
        return error(HttpStatus.CONFLICT, "ZONE_CLOSED", ex.getMessage(), null);
    }
    @ExceptionHandler(RestaurantLocationMissingException.class)
    ResponseEntity<ApiError> restaurantLocationMissing(RestaurantLocationMissingException ex) {
        return error(HttpStatus.CONFLICT, "RESTAURANT_LOCATION_MISSING", ex.getMessage(), null);
    }
    @ExceptionHandler(RestaurantPayoutNotReadyException.class)
    ResponseEntity<ApiError> restaurantPayoutNotReady(RestaurantPayoutNotReadyException ex) {
        return error(HttpStatus.CONFLICT, "RESTAURANT_PAYOUT_NOT_READY", ex.getMessage(), null);
    }
    @ExceptionHandler(FeeBandNotFoundException.class)
    ResponseEntity<ApiError> feeBandNotFound(FeeBandNotFoundException ex) {
        return error(HttpStatus.NOT_FOUND, "FEE_BAND_NOT_FOUND", ex.getMessage(), null);
    }
    @ExceptionHandler(NoFeeBandMatchedException.class)
    ResponseEntity<ApiError> noFeeBandMatched(NoFeeBandMatchedException ex) {
        return error(HttpStatus.CONFLICT, "PRICING_MISCONFIGURED", ex.getMessage(), null);
    }
    @ExceptionHandler(PricingConflictException.class)
    ResponseEntity<ApiError> pricingConflict(PricingConflictException ex) {
        return error(HttpStatus.CONFLICT, "PRICING_CONFLICT", ex.getMessage(), null);
    }
    @ExceptionHandler(InvalidFeeBandsException.class)
    ResponseEntity<ApiError> invalidFeeBands(InvalidFeeBandsException ex) {
        return error(HttpStatus.CONFLICT, "INVALID_FEE_BANDS", ex.getMessage(), null);
    }
    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> handleAny(Exception ex) {
        if (ex instanceof ErrorResponse errorResponse) {
            return build(errorResponse.getStatusCode(), "REQUEST_ERROR", errorResponse.getBody().getDetail(), null);
        }
        log.error("Unhandled exception", ex);
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "Something went wrong", null);
    }
    private ResponseEntity<ApiError> error(HttpStatus status, String code, String message, Map<String, String> fieldErrors) {
        return build(status, code, message, fieldErrors);
    }
    private ResponseEntity<ApiError> build(HttpStatusCode status, String code, String message, Map<String, String> fieldErrors) {
        return ResponseEntity.status(status)
                .body(new ApiError(Instant.now(), status.value(), code, message, fieldErrors, currentTraceId()));
    }
    private String currentTraceId() {
        Span span = tracer.currentSpan();
        return span == null ? null : span.context().traceId();
    }
}
