package com.covia.api.global.response;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum CommonSuccessCode implements ResponseCode {
    OK("COM_SUC-001", HttpStatus.OK, "요청이 성공했습니다."),
    CREATED("COM_SUC-002", HttpStatus.CREATED, "생성되었습니다.");

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;
}
