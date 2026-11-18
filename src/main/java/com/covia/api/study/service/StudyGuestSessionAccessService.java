package com.covia.api.study.service;

import com.covia.api.study.api.login.GuestSessionAccess;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.repository.StudyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class StudyGuestSessionAccessService implements GuestSessionAccess {

    private final StudyRepository studyRepository;
    private final StudyMemberRepository studyMemberRepository;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean lockAndCheckActive(Long studyId, Long guestId, Long memberId) {
        if (studyRepository.findAvailableForUpdate(studyId).isEmpty()) {
            return false;
        }

        return studyMemberRepository.findActiveGuestForUpdate(studyId, guestId, memberId).isPresent();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isActive(Long studyId, Long guestId, Long memberId) {
        return studyMemberRepository.existsActiveGuest(studyId, guestId, memberId);
    }
}
