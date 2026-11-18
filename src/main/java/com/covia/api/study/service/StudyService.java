package com.covia.api.study.service;

import com.covia.api.global.error.BizException;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.dto.StudyMemberOut;
import com.covia.api.study.dto.StudyOut;
import com.covia.api.study.dto.StudyPermissionsUpdateIn;
import com.covia.api.study.dto.StudyUpdateIn;
import com.covia.api.study.entity.Study;
import com.covia.api.study.entity.StudyMember;
import com.covia.api.study.enums.StudyRole;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.repository.StudyRepository;
import com.covia.api.user.api.UserAccountAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class StudyService {
    private final StudyRepository studies;
    private final StudyMemberRepository members;
    private final UserAccountAccess accounts;

    @Transactional
    public StudyOut create(Long userId, StudyCreateIn input) {
        if (!accounts.lockAndCheckActive(userId)) {
            throw new BizException(StudyErrorCode.ACTIVE_ACCOUNT_REQUIRED);
        }
        var study = studies.save(new Study(userId, input.title(), input.purpose(), input.description(), input.permissions()));
        return StudyOut.from(members.save(new StudyMember(study, userId)));
    }

    public List<StudyOut> list(Long userId) {
        return members.findVisible(userId, null).stream().map(StudyOut::from).toList();
    }

    public List<StudyMemberOut> listMembers(Long userId, Long studyId) {
        var result = members.findVisibleMembers(userId, studyId);
        // 조회 가능한 활성 멤버라면 본인도 결과에 포함된다.
        if (result.isEmpty()) {
            throw new BizException(StudyErrorCode.STUDY_NOT_FOUND);
        }
        return result;
    }

    @Transactional
    public StudyOut update(Long userId, Long studyId, StudyUpdateIn input) {
        var member = requireLeaderForUpdate(userId, studyId);
        member.getStudy().updateDetails(input.title(), input.purpose(), input.description(), input.descriptionProvided());
        return StudyOut.from(member);
    }

    @Transactional
    public StudyOut updatePermissions(Long userId, Long studyId, StudyPermissionsUpdateIn input) {
        var member = requireLeaderForUpdate(userId, studyId);
        member.getStudy().updatePermissions(input.permissions());
        return StudyOut.from(member);
    }

    private StudyMember requireLeaderForUpdate(Long userId, Long studyId) {
        if (!accounts.lockAndCheckActive(userId)) {
            throw new BizException(StudyErrorCode.STUDY_NOT_FOUND);
        }
        var member = members.findActiveForUpdate(userId, studyId)
                .orElseThrow(() -> new BizException(StudyErrorCode.STUDY_NOT_FOUND));
        if (member.effectiveRole() != StudyRole.LEADER) {
            throw new BizException(StudyErrorCode.LEADER_REQUIRED);
        }
        return member;
    }

    public StudyOut detail(Long userId, Long studyId) {
        return members.findVisible(userId, studyId).stream()
                .findFirst().map(StudyOut::from).orElseThrow(() -> new BizException(StudyErrorCode.STUDY_NOT_FOUND));
    }

    public StudyOut detailForGuest(
            Long guestId,
            Long guestStudyId,
            Long memberId,
            Long requestedStudyId
    ) {
        if (!guestStudyId.equals(requestedStudyId)) {
            throw new BizException(StudyErrorCode.STUDY_NOT_FOUND);
        }

        return members.findVisibleGuest(
                        requestedStudyId,
                        guestId,
                        memberId
                )
                .map(StudyOut::from)
                .orElseThrow(() ->
                        new BizException(StudyErrorCode.STUDY_NOT_FOUND)
                );
    }
}
