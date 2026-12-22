package com.mealmove.order.exception;

import com.mealmove.order.dto.ApiError;
import com.mealmove.order.service.OrderNotFoundException;
import com.mealmove.order.service.OrderValidationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import java.time.Instant;

@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(OrderNotFoundException.class)
    ResponseEntity<ApiError> notFound() { return error(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"); }
    @ExceptionHandler(IllegalStateException.class)
    ResponseEntity<ApiError> conflict(IllegalStateException ex) { return error(HttpStatus.CONFLICT, "INVALID_ORDER_STATE", ex.getMessage()); }
    @ExceptionHandler(OrderValidationException.class)
    ResponseEntity<ApiError> invalidOrder(OrderValidationException ex) { return error(HttpStatus.CONFLICT, "ORDER_VALIDATION_FAILED", ex.getMessage()); }
    private ResponseEntity<ApiError> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(new ApiError(Instant.now(), status.value(), code, message, null));
    }
}
