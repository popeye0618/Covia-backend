package com.covia.api.auth.error;

import com.covia.api.global.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum AuthErrorCode implements ErrorCode {

    EMAIL_ALREADY_AUTHENTICATED("AUTH_ERR-002", HttpStatus.CONFLICT, "현재 세션에서 이미 인증된 이메일입니다."),
    RESEND_COOLDOWN("AUTH_ERR-003", HttpStatus.TOO_MANY_REQUESTS, "인증메일은 1분마다 요청할 수 있습니다."),
    CODE_EXPIRED("AUTH_ERR-004", HttpStatus.BAD_REQUEST, "인증코드가 없거나 만료되었습니다. 다시 요청해주세요."),
    CODE_MISMATCH("AUTH_ERR-005", HttpStatus.BAD_REQUEST, "인증코드가 일치하지 않습니다."),
    TOO_MANY_ATTEMPTS("AUTH_ERR-006", HttpStatus.TOO_MANY_REQUESTS, "인증 시도 횟수를 초과했습니다. 새 코드를 요청해주세요."),
    EMAIL_NOT_AUTHENTICATED("AUTH_ERR-007", HttpStatus.BAD_REQUEST, "이메일 인증을 완료해주세요."),
    INVALID_CREDENTIALS("AUTH_ERR-008", HttpStatus.UNAUTHORIZED, "이메일 또는 비밀번호가 올바르지 않습니다."),
    LOGIN_NOT_ALLOWED("AUTH_ERR-009", HttpStatus.FORBIDDEN, "로그인할 수 없는 계정입니다."),
    WITHDRAWAL_PASSWORD_MISMATCH("AUTH_ERR-010", HttpStatus.BAD_REQUEST, "현재 비밀번호가 일치하지 않습니다."),
    ALREADY_LOGGED_IN("AUTH_ERR-011", HttpStatus.CONFLICT, "로그아웃 후 다시 로그인해주세요."),
    SESSION_INVALID("AUTH_ERR-012", HttpStatus.UNAUTHORIZED, "유효하지 않은 세션입니다. 다시 로그인해주세요."),
    ;

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;
}
