package com.covia.api.global.response;

import com.covia.api.global.error.ErrorCode;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.ResponseEntity;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(
        String code,
        String message,
        T data
) {

    public static ResponseEntity<ApiResponse<Void>> ok() {
        return of(CommonSuccessCode.OK, null, null);
    }

    public static ResponseEntity<ApiResponse<Void>> ok(ResponseCode code) {
        return of(code, null, null);
    }

    public static ResponseEntity<ApiResponse<Void>> ok(
            ResponseCode code,
            String message
    ) {
        return of(code, message, null);
    }

    public static <T> ResponseEntity<ApiResponse<T>> ok(
            ResponseCode code,
            String message,
            T data
    ) {
        return of(code, message, data);
    }

    public static ResponseEntity<ApiResponse<Void>> error(ErrorCode code) {
        return of(code, null, null);
    }

    public static ResponseEntity<ApiResponse<Void>> error(
            ErrorCode code,
            String message
    ) {
        return of(code, message, null);
    }

    public static <T> ResponseEntity<ApiResponse<T>> error(
            ErrorCode code,
            String message,
            T data
    ) {
        return of(code, message, data);
    }

    private static <T> ResponseEntity<ApiResponse<T>> of(
            ResponseCode code,
            String message,
            T data
    ) {
        ApiResponse<T> body = new ApiResponse<>(
                code.getCode(),
                message != null ? message : code.getDefaultMessage(),
                data
        );

        return ResponseEntity.status(code.getHttpStatus())
                .body(body);
    }
}