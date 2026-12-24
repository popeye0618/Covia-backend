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
    LEADER_REQUIRED("STUDY_ERR-005", HttpStatus.FORBIDDEN, "현재 스터디장만 이 작업을 수행할 수 있습니다."),
    ACTIVE_MEMBER_NOT_FOUND("STUDY_ERR-006", HttpStatus.NOT_FOUND, "이 스터디의 활성 회원을 찾을 수 없습니다."),
    LEADER_ROLE_FIXED("STUDY_ERR-007", HttpStatus.CONFLICT, "스터디장의 역할은 운영자 지정·해제로 변경할 수 없습니다."),
    STUDY_CLOSED("STUDY_ERR-008", HttpStatus.CONFLICT, "종료된 스터디입니다."),
    LEADER_VERSION_CONFLICT("STUDY_ERR-009", HttpStatus.CONFLICT, "스터디장이 변경되었습니다. 스터디를 다시 조회해주세요."),
    SELF_TRANSFER("STUDY_ERR-010", HttpStatus.CONFLICT, "다른 활성 회원을 다음 스터디장으로 선택해주세요."),
    LEADER_CANNOT_LEAVE("STUDY_ERR-011", HttpStatus.CONFLICT, "스터디장을 승계하거나 스터디를 종료한 뒤 나갈 수 있습니다."),
    REMOVAL_DENIED("STUDY_ERR-012", HttpStatus.FORBIDDEN, "스터디원 강퇴 권한이 없습니다."),
    LEADER_CANNOT_BE_REMOVED("STUDY_ERR-013", HttpStatus.CONFLICT, "스터디장은 강퇴할 수 없습니다."),
    REMOVED_MEMBER_NOT_FOUND("STUDY_ERR-014", HttpStatus.NOT_FOUND, "이 스터디의 강퇴 목록에서 회원을 찾을 수 없습니다.");

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;
}
