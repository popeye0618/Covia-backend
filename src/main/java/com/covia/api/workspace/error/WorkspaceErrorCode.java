package com.covia.api.workspace.error;

import com.covia.api.global.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum WorkspaceErrorCode implements ErrorCode {

    INVALID_WORKSPACE_NAME("WORKSPACE_ERR-001", HttpStatus.BAD_REQUEST, "공간 이름은 1자 이상 120자 이하여야 합니다.");

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;
}