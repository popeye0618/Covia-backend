package com.covia.api.studysession.service;

import com.covia.api.study.api.SessionStudyAccess;
import com.covia.api.study.dto.StudyOut;
import com.covia.api.study.enums.StudyAction;
import com.covia.api.studysession.dto.SessionHeaderOut;
import com.covia.api.studysession.enums.SessionStatus;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.StudySessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;

@Component
@RequiredArgsConstructor
public class SessionAccess {
    private final SessionStudyAccess studies;
    private final StudySessionRepository store;

    public SessionHeaderOut write(long user, long study, long session, Collection<Long> participants, StudyAction action) {
        var membership = studies.lockForSession(user, study, participants);
        require(membership, action);
        return store.header(study, session);
    }

    public SessionHeaderOut prepare(long user, long study, long session, StudyAction action) {
        var header = write(user, study, session, List.of(), action);
        preparing(header);
        return header;
    }

    public void discuss(long user, long study, long session) {
        var header = write(user, study, session, List.of(), null);
        if (header.status() == SessionStatus.IN_PROGRESS) {
            throw SessionErrorCode.PHASE.failure();
        }
    }

    public static void preparing(SessionHeaderOut header) {
        if (header.status() != SessionStatus.PREPARING) {
            throw SessionErrorCode.PHASE.failure();
        }
    }

    public static void require(StudyOut membership, StudyAction action) {
        if (action != null && !membership.allowedActions().contains(action)) {
            throw SessionErrorCode.DENIED.failure();
        }
    }

    public static void version(long actual, long expected) {
        if (actual != expected) {
            throw SessionErrorCode.STALE.failure();
        }
    }

    public static void owner(long actual, long caller) {
        if (actual != caller) {
            throw SessionErrorCode.DENIED.failure();
        }
    }
}
