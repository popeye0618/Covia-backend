package com.covia.api.workspace.error;

import com.covia.api.global.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum WorkspaceErrorCode implements ErrorCode {

    INVALID_WORKSPACE_NAME("WORKSPACE_ERR-001", HttpStatus.BAD_REQUEST, "공간 이름은 1자 이상 120자 이하여야 합니다."),
    WORKSPACE_NOT_OPEN("WORKSPACE_ERR-002", HttpStatus.CONFLICT, "운영 중인 공간에서만 가능한 작업입니다."),
    WORKSPACE_OWNER_REQUIRED("WORKSPACE_ERR-003", HttpStatus.FORBIDDEN, "공간 소유자만 처리할 수 있습니다."),
    PERSONAL_WORKSPACE_TRANSFER_NOT_ALLOWED("WORKSPACE_ERR-004", HttpStatus.CONFLICT, "개인 공간의 소유권은 이전할 수 없습니다."),
    INVALID_TRANSFER_TARGET("WORKSPACE_ERR-005", HttpStatus.BAD_REQUEST, "다른 활성 멤버를 승계 대상으로 지정해주세요."),
    INVALID_WITHDRAWAL_DECISIONS("WORKSPACE_ERR-006", HttpStatus.BAD_REQUEST, "소유한 조직 공간마다 종료 또는 승계를 한 번씩 지정해주세요."),
    ;

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;
}