package com.covia.api.studysession;

import com.covia.api.study.api.SessionStudyAccess;
import com.covia.api.study.dto.StudyOut;
import com.covia.api.study.enums.StudyAction;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.Collection;
import java.util.List;
import static com.covia.api.studysession.SessionView.*;

@Component
@RequiredArgsConstructor
class SessionAccess {
    private final SessionStudyAccess studies;
    private final SessionStore store;

    Header write(long user, long study, long session, Collection<Long> participants, StudyAction action) {
        var membership = studies.lockForSession(user, study, participants);
        require(membership, action);
        return store.header(study, session);
    }

    Header prepare(long user, long study, long session, StudyAction action) {
        var header = write(user, study, session, List.of(), action);
        preparing(header);
        return header;
    }

    void discuss(long user, long study, long session) {
        var header = write(user, study, session, List.of(), null);
        if (header.status() == Status.IN_PROGRESS) throw SessionError.PHASE.failure();
    }

    static void preparing(Header header) {
        if (header.status() != Status.PREPARING) throw SessionError.PHASE.failure();
    }

    static void require(StudyOut membership, StudyAction action) {
        if (action != null && !membership.allowedActions().contains(action)) throw SessionError.DENIED.failure();
    }

    static void version(long actual, long expected) {
        if (actual != expected) throw SessionError.STALE.failure();
    }

    static void owner(long actual, long caller) {
        if (actual != caller) throw SessionError.DENIED.failure();
    }
}
