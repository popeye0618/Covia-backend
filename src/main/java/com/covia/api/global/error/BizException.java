package com.covia.api.global.error;

import lombok.Getter;

import java.util.Objects;

@Getter
public class BizException extends RuntimeException {
    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        this(errorCode, errorCode.getDefaultMessage());
    }

    public BizException(ErrorCode errorCode, String message) {
        super(Objects.requireNonNull(message));
        this.errorCode = Objects.requireNonNull(errorCode);
    }
}
