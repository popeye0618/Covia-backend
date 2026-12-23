package com.covia.api.study.service;

import com.covia.api.global.error.BizException;
import com.covia.api.study.api.StudyLiveAccess;
import com.covia.api.study.error.StudyErrorCode;
import com.covia.api.study.repository.StudyMemberRepository;
import com.covia.api.study.repository.StudyRepository;
import com.covia.api.user.api.withdrawal.WithdrawalCallback;
import com.covia.api.user.api.withdrawal.WithdrawalContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class StudyWithdrawalCallback implements WithdrawalCallback {
    private final StudyRepository studies;
    private final StudyMemberRepository members;
    private final StudyLiveAccess liveAccess;

    @Override
    public void validate(WithdrawalContext context) {
        if (studies.findFirstByLeaderUserIdAndClosedAtIsNullAndDeletedAtIsNullOrderById(context.userId()).isPresent()) {
            throw new BizException(StudyErrorCode.LEADER_CANNOT_WITHDRAW);
        }
    }

    @Override
    public void execute(WithdrawalContext context) {
        var studyIds = members.findActiveStudyIds(context.userId());
        members.leaveActiveStudies(context.userId(), context.withdrawnAt());
        liveAccess.leave(context.userId(), studyIds);
    }
}
