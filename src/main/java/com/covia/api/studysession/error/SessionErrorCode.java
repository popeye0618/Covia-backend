package com.covia.api.studysession.error;

import com.covia.api.global.error.BizException;
import com.covia.api.global.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum SessionErrorCode implements ErrorCode {
    MISSING("SES_ERR-001", HttpStatus.NOT_FOUND, "해당 회차 또는 준비 항목을 찾을 수 없습니다."),
    DENIED("SES_ERR-002", HttpStatus.FORBIDDEN, "이 작업을 할 권한이 없습니다."),
    PHASE("SES_ERR-003", HttpStatus.CONFLICT, "현재 회차 상태에서는 이 작업을 할 수 없습니다."),
    STALE("SES_ERR-004", HttpStatus.CONFLICT, "다른 멤버가 내용을 변경했습니다. 최신 내용을 확인해주세요."),
    ALREADY_LIVE("SES_ERR-005", HttpStatus.CONFLICT, "진행 중인 회차를 먼저 마쳐주세요."),
    CHECK_CHOICE("SES_ERR-006", HttpStatus.CONFLICT, "기존 완료 체크를 유지하거나 모두 해제할지 선택해주세요."),
    REQUEST_REUSED("SES_ERR-007", HttpStatus.CONFLICT, "이미 다른 내용으로 사용한 생성 요청입니다."),
    FILE_LIMIT("SES_ERR-008", HttpStatus.CONFLICT, "한 회차에는 파일을 20개까지 올릴 수 있습니다."),
    BAD_FILE("SES_ERR-009", HttpStatus.BAD_REQUEST, "허용된 형식과 크기의 파일을 선택해주세요."),
    INFECTED("SES_ERR-010", HttpStatus.UNPROCESSABLE_CONTENT, "파일 검사에서 위협이 발견되었습니다."),
    FILE_UNAVAILABLE("SES_ERR-011", HttpStatus.SERVICE_UNAVAILABLE, "파일 서비스를 사용할 수 없습니다. 다시 시도해주세요."),
    BAD_LINK("SES_ERR-012", HttpStatus.BAD_REQUEST, "http 또는 https 웹 주소를 입력해주세요."),
    START_DISABLED("SES_ERR-013", HttpStatus.SERVICE_UNAVAILABLE, "회차 시작 기능을 준비하고 있습니다."),
    RECORDING_CONSENT_REQUIRED("SES_ERR-014", HttpStatus.FORBIDDEN, "이 회차에 입장하려면 녹음·녹화에 동의해주세요."),
    ENTRY_BANNED("SES_ERR-015", HttpStatus.FORBIDDEN, "이 회차에서 강퇴되어 다시 입장할 수 없습니다."),
    ROOM_FULL("SES_ERR-016", HttpStatus.CONFLICT, "화상 정원 6명이 모두 찼습니다."),
    RESERVATION_EXPIRED("SES_ERR-017", HttpStatus.CONFLICT, "기존 입장 예약이 만료되었거나 해제되었습니다. 다시 입장해주세요."),
    LIVE_UNAVAILABLE("SES_ERR-018", HttpStatus.SERVICE_UNAVAILABLE, "화상 입장을 준비 중입니다."),
    INVALID_LIVE_SIGNATURE("SES_ERR-019", HttpStatus.UNAUTHORIZED, "화상 서버 알림의 서명을 확인할 수 없습니다.");

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;

    public BizException failure() {
        return new BizException(this);
    }
}
