package com.covia.api.user.enums;

import lombok.Getter;

@Getter
public enum UserStatus {
    ACTIVE,     // 정상 이용 가능
    DORMANT,    // 휴면
    SUSPENDED,  // 이용 정지
    WITHDRAWN   // 탈퇴
}
