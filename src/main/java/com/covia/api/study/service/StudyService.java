package com.covia.api.study.service;

import com.covia.api.global.error.BizException;
import com.covia.api.study.dto.StudyCreateIn;
import com.covia.api.study.dto.StudyOut;
import com.covia.api.study.entity.Study;
import com.covia.api.study.entity.StudyMember;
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

    public StudyOut detail(Long userId, Long studyId) {
        return members.findVisible(userId, studyId).stream()
                .findFirst().map(StudyOut::from).orElseThrow(() -> new BizException(StudyErrorCode.STUDY_NOT_FOUND));
    }
}
