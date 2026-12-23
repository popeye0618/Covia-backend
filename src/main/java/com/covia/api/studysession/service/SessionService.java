package com.covia.api.studysession.service;

import com.covia.api.study.api.SessionStudyAccess;
import com.covia.api.studysession.dto.PersonalTaskCreateIn;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionDetailOut;
import com.covia.api.studysession.dto.SessionHeaderOut;
import com.covia.api.studysession.dto.SessionPlanUpdateIn;
import com.covia.api.studysession.dto.SessionPresentation;
import com.covia.api.studysession.enums.SessionStatus;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.LiveDisconnectTasks;
import com.covia.api.studysession.repository.PreparationRepository;
import com.covia.api.studysession.repository.SessionSeatRepository;
import com.covia.api.studysession.repository.StudySessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.covia.api.study.enums.StudyAction.ASSIGN_PERSONAL_TASK;
import static com.covia.api.study.enums.StudyAction.CREATE_SESSION;
import static com.covia.api.study.enums.StudyAction.EDIT_SESSION;
import static com.covia.api.study.enums.StudyAction.END_SESSION;
import static com.covia.api.study.enums.StudyAction.SET_COMMON_TASK;
import static com.covia.api.study.enums.StudyAction.START_SESSION;

@Service
@RequiredArgsConstructor
@Transactional
public class SessionService {

    private final SessionStudyAccess studies;
    private final SessionAccess access;
    private final StudySessionRepository store;
    private final PreparationRepository tasks;
    private final SessionSeatRepository seats;
    private final LiveDisconnectTasks disconnects;
    private final JsonMapper json;
    @Value("${app.study-session.start-enabled}")
    private boolean startEnabled;

    @Transactional(readOnly = true)
    public List<SessionHeaderOut> list(long user, long study) {
        studies.detail(user, study);
        return store.list(study);
    }

    @Transactional(readOnly = true)
    public SessionDetailOut detail(long user, long study, long session) {
        studies.detail(user, study);
        return store.detail(study, session);
    }

    public SessionHeaderOut create(long user, long study, UUID key, SessionCreateIn in) {
        var targets = in.personalTasks().stream().map(PersonalTaskCreateIn::ownerId).filter(Objects::nonNull).distinct().toList();
        var membership = studies.lockForSession(user, study, targets);
        SessionAccess.require(membership, CREATE_SESSION);
        if (!in.commonTasks().isEmpty()) {
            SessionAccess.require(membership, SET_COMMON_TASK);
        }
        if (targets.stream().anyMatch(id -> id != user)) {
            SessionAccess.require(membership, ASSIGN_PERSONAL_TASK);
        }
        String hash = hash(in);
        var previous = store.findCreateRequest(study, user, key);
        if (previous.isPresent()) {
            if (!hash.equals(previous.get().requestHash())) {
                throw SessionErrorCode.REQUEST_REUSED.failure();
            }
            return store.header(study, previous.get().id());
        }
        long session = store.insert(study, user, key, hash, in);
        for (var task : in.commonTasks()) {
            tasks.insertCommon(session, task);
        }
        for (var task : in.personalTasks()) {
            tasks.insertPersonal(session, user, task);
        }
        return store.header(study, session);
    }

    public void edit(long user, long study, long session, SessionPlanUpdateIn in) {
        var presenters = in.presentations().stream().map(SessionPresentation::presenterId).distinct().toList();
        var header = access.write(user, study, session, presenters, EDIT_SESSION);
        SessionAccess.preparing(header);
        SessionAccess.version(header.version(), in.version());
        store.updatePlan(session, in);
    }

    public SessionHeaderOut start(long user, long study, long session) {
        var header = access.write(user, study, session, List.of(), START_SESSION);
        if (!startEnabled) {
            throw SessionErrorCode.START_DISABLED.failure();
        }
        if (header.status() == SessionStatus.IN_PROGRESS) {
            return header;
        }
        SessionAccess.preparing(header);
        store.requireNoLiveSession(study);
        store.markStarted(session);
        return store.header(study, session);
    }

    public SessionHeaderOut end(long user, long study, long session) {
        var header = access.write(user, study, session, List.of(), END_SESSION);
        if (header.status() == SessionStatus.ENDED) {
            return header;
        }
        if (header.status() != SessionStatus.IN_PROGRESS) {
            throw SessionErrorCode.PHASE.failure();
        }
        store.markEnded(session, json.writeValueAsString(store.questions(session)));
        if (seats.clear(session)) {
            disconnects.enqueueRoom(session);
        }
        return store.header(study, session);
    }

    private String hash(SessionCreateIn input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(input)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
