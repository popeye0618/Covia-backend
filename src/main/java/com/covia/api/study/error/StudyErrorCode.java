package com.covia.api.study.error;

import com.covia.api.global.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum StudyErrorCode implements ErrorCode {
    STUDY_NOT_FOUND("STUDY_ERR-001", HttpStatus.NOT_FOUND, "스터디를 찾을 수 없습니다."),
    INVALID_PERMISSION("STUDY_ERR-002", HttpStatus.BAD_REQUEST, "해당 행동에 허용된 권한 범위를 선택해주세요."),
    LEADER_CANNOT_WITHDRAW("STUDY_ERR-003", HttpStatus.CONFLICT, "운영 중인 스터디의 장은 현재 회원 탈퇴를 할 수 없습니다."),
    ACTIVE_ACCOUNT_REQUIRED("STUDY_ERR-004", HttpStatus.FORBIDDEN, "활성 회원만 스터디를 개설할 수 있습니다."),
    LEADER_REQUIRED("STUDY_ERR-005", HttpStatus.FORBIDDEN, "스터디장만 스터디 정보와 권한 설정을 변경할 수 있습니다.");

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;
}
