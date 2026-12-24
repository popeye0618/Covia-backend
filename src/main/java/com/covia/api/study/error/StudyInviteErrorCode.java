package com.covia.api.study.error;

import com.covia.api.global.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

@Getter
@RequiredArgsConstructor
public enum StudyInviteErrorCode implements ErrorCode {

    INVALID_INVITE(
            "INVITE_ERR-001", HttpStatus.NOT_FOUND,
            "초대가 만료되었거나 사용할 수 없습니다."
    ),
    INVITER_REQUIRED(
            "INVITE_ERR-002", HttpStatus.FORBIDDEN,
            "스터디장만 초대를 발급할 수 있습니다."
    ),
    TARGET_MISMATCH(
            "INVITE_ERR-003", HttpStatus.FORBIDDEN,
            "초대받은 이메일의 계정으로 로그인해주세요."
    ),
    ACCOUNT_REQUIRED(
            "INVITE_ERR-004", HttpStatus.FORBIDDEN,
            "활성 회원만 스터디에 참여할 수 있습니다."
    ),
    REJOIN_BLOCKED(
            "INVITE_ERR-005", HttpStatus.CONFLICT,
            "나가거나 강퇴된 스터디에는 현재 초대로 참여할 수 없습니다. 새 초대가 필요합니다."
    ),
    ISSUE_FAILED(
            "INVITE_ERR-006", HttpStatus.SERVICE_UNAVAILABLE,
            "초대코드를 발급하지 못했습니다. 다시 시도해주세요."
    ),
    ALREADY_MEMBER(
            "INVITE_ERR-007", HttpStatus.CONFLICT,
            "이미 참여 중인 스터디원입니다."
    ),
    RECIPIENT_REMOVED(
            "INVITE_ERR-008", HttpStatus.CONFLICT,
            "강퇴를 해제한 뒤 다시 초대해주세요."
    );

    private final String code;
    private final HttpStatus httpStatus;
    private final String defaultMessage;
}
