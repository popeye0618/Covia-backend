package com.covia.api.study.api;

public interface StudyActivity {
    // 호출자가 이미 스터디 행을 잠근 상태에서 확인한다.
    void requireNoLiveSession(long studyId);
}
