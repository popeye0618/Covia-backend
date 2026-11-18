package com.covia.api.study.api.login;

import java.util.Optional;

public interface GuestLoginQuery {

    Optional<Long> findStudyIdByPublicId(String publicId);

    Optional<Account> findByStudyIdAndEmail(Long studyId, String email);

    record Account(
            Long guestId,
            Long studyId,
            Long memberId,
            String passwordHash
    ) {}
}
