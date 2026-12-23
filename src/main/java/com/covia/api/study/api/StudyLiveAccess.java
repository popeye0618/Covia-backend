package com.covia.api.study.api;

import java.util.Collection;

public interface StudyLiveAccess {
    void leave(long userId, Collection<Long> studyIds);
}
