package com.covia.api.studysession.service;

import com.covia.api.studysession.dto.SessionJoinIn;
import com.covia.api.studysession.dto.SessionJoinOut;

public class LiveJoinService {

    public LiveJoinService(SessionLiveEntryService seats, String serverUrl, String apiKey, String apiSecret) {
    }

    public SessionJoinOut join(long userId, long studyId, long sessionId, SessionJoinIn input) {
        throw new UnsupportedOperationException("화상 입장은 아직 구현되지 않았습니다.");
    }
}
