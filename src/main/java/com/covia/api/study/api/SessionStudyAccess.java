package com.covia.api.study.api;

import com.covia.api.study.dto.StudyOut;
import java.util.Collection;

public interface SessionStudyAccess {
    StudyOut detail(Long userId, Long studyId);
    StudyOut lockForSession(long userId, long studyId, Collection<Long> participants);
}
