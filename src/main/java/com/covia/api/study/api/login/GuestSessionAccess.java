package com.covia.api.study.api.login;

public interface GuestSessionAccess {

    boolean lockAndCheckActive(Long studyId, Long guestId, Long memberId);

    boolean isActive(Long studyId, Long guestId, Long memberId);
}
