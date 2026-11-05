package com.covia.api.user.error;

import com.covia.api.global.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum UserErrorCode implements ErrorCode {

    USER_NOT_FOUND("USER_ERR-001", HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."),
    AUTH_IDENTITY_ALREADY_LINKED("USER_ERR-002", HttpStatus.CONFLICT, "이미 다른 회원에게 연결된 인증 정보입니다."),
    EMAIL_ALREADY_REGISTERED("USER_ERR-003", HttpStatus.CONFLICT, "이미 가입된 이메일입니다."),
    ;

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;
}
