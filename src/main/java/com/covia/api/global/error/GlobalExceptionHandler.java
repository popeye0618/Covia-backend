package com.covia.api.global.error;

import com.covia.api.global.response.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    // 직접 발생시킨 비즈니스 예외
    @ExceptionHandler(BizException.class)
    public ResponseEntity<ApiResponse<Void>> handleBizException(
            BizException ex
    ) {
        ErrorCode code = ex.getErrorCode();

        return ApiResponse.error(ex.getErrorCode(), ex.getMessage());
    }

    // @Valid 요청 DTO 검증 실패
    @Override
    protected @Nullable ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request
    ) {
        String message = ex.getBindingResult().getAllErrors().stream()
                .findFirst()
                .map(error -> error.getDefaultMessage())
                .orElse(null);

        Object body = ApiResponse.error(
                CommonErrorCode.INVALID_INPUT,
                message
        ).getBody();

        return handleExceptionInternal(ex, body, headers, status, request);
    }

    // Spring MVC 예외의 바디를 ApiResponse로 통일
    @Override
    protected @Nullable ResponseEntity<Object> handleExceptionInternal(
            Exception ex,
            @Nullable Object body,
            HttpHeaders headers,
            HttpStatusCode status,
            WebRequest request
    ) {
        if (status.is5xxServerError()) {
            log.error("Spring MVC 처리 중 서버 오류", ex);
        }

        Object responseBody;

        if (body instanceof ApiResponse<?> apiResponse) {
            responseBody = apiResponse;
        } else {
            responseBody = switch (status.value()) {
                case 400 -> ApiResponse.error(
                        CommonErrorCode.INVALID_INPUT
                ).getBody();

                case 500 -> ApiResponse.error(
                        CommonErrorCode.INTERNAL_ERROR
                ).getBody();

                default -> new ApiResponse<Void>(
                        "HTTP_" + status.value(),
                        status.is5xxServerError()
                                ? "서버 오류가 발생했습니다."
                                : "요청을 처리할 수 없습니다.",
                        null
                );
            };
        }

        // Spring이 정한 상태 코드와 헤더를 보존한다.
        return super.handleExceptionInternal(
                ex, responseBody, headers, status, request
        );
    }

    // 위에서 처리하지 못한 예외
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResponse<Void>> handleUnexpectedException(
            Exception ex
    ) throws Exception {
        // 인증·인가 예외는 Spring Security의 처리 경로로 전달한다.
        if (ex instanceof AuthenticationException || ex instanceof AccessDeniedException) {
            throw ex;
        }

        log.error("처리하지 못한 서버 오류", ex);

        return ApiResponse.error(CommonErrorCode.INTERNAL_ERROR);
    }

}
