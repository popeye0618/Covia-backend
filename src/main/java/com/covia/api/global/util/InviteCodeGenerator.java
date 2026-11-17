package com.covia.api.global.util;

import java.security.SecureRandom;

public final class InviteCodeGenerator {

    private static final int CODE_LENGTH = 8;
    private static final String CHARACTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private InviteCodeGenerator() {
    }

    /**
     * 혼동하기 쉬운 0, O, 1, I를 제외한 8자리 초대코드를 생성한다.
     * 코드의 유일성은 보장하지 않으므로 저장 시 중복 확인과 재시도가 필요하다.
     */
    public static String generate() {
        StringBuilder code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(CHARACTERS.charAt(RANDOM.nextInt(CHARACTERS.length())));
        }
        return code.toString();
    }
}
