package com.covia.api.global.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum CommonErrorCode implements ErrorCode {
    INVALID_INPUT("COM_ERR-001", HttpStatus.BAD_REQUEST, "입력값을 확인해주세요."),
    INTERNAL_ERROR("COM_ERR-002", HttpStatus.INTERNAL_SERVER_ERROR, "서버 오류가 발생했습니다.")
    ;

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;
}
