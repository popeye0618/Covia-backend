package com.covia.api.study.service;

import com.covia.api.study.api.login.GuestLoginQuery;
import com.covia.api.study.entity.StudyMember;
import com.covia.api.study.repository.StudyGuestRepository;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.repository.StudyRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StudyGuestLoginQueryService implements GuestLoginQuery {

    private final StudyGuestRepository studyGuestRepository;
    private final StudyMemberRepository studyMemberRepository;
    private final StudyRepository studyRepository;

    @Override
    public Optional<Long> findStudyIdByPublicId(String publicId) {
        return studyRepository.findAvailableIdByPublicId(publicId);
    }

    @Override
    public Optional<Account> findByStudyIdAndEmail(Long studyId, String email) {
        return studyGuestRepository.findByStudyIdAndEmail(studyId, email)
                .flatMap(guest ->
                        studyMemberRepository.findByStudy_IdAndGuestId(studyId, guest.getId())
                                .filter(member ->
                                        member.getMemberStatus() == StudyMember.Status.ACTIVE
                                )
                                .filter(member ->
                                        member.getStudy().getDeletedAt() == null
                                )
                                .map(member -> new Account(
                                        guest.getId(),
                                        guest.getStudyId(),
                                        member.getId(),
                                        guest.getPasswordHash()
                                ))
                );
    }
}
