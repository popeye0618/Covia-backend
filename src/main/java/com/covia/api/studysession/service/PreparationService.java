package com.covia.api.studysession.service;

import com.covia.api.studysession.dto.CommonTaskCheckIn;
import com.covia.api.studysession.dto.CommonTaskCreateIn;
import com.covia.api.studysession.dto.CommonTaskUpdateIn;
import com.covia.api.studysession.dto.PersonalTaskCreateIn;
import com.covia.api.studysession.dto.PersonalTaskUpdateIn;
import com.covia.api.studysession.enums.CheckPolicy;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.PreparationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.covia.api.study.enums.StudyAction.ASSIGN_PERSONAL_TASK;
import static com.covia.api.study.enums.StudyAction.SET_COMMON_TASK;

@Service
@RequiredArgsConstructor
@Transactional
public class PreparationService {
    private final PreparationRepository tasks;
    private final SessionAccess access;

    public void addCommon(long user, long study, long session, CommonTaskCreateIn in) {
        access.prepare(user, study, session, SET_COMMON_TASK);
        tasks.insertCommon(session, in);
    }

    public void editCommon(long user, long study, long session, long id, CommonTaskUpdateIn in) {
        access.prepare(user, study, session, SET_COMMON_TASK);
        SessionAccess.version(tasks.taskVersion(session, id), in.version());
        boolean checked = tasks.hasChecks(id);
        if (checked && in.checks() == null) {
            throw SessionErrorCode.CHECK_CHOICE.failure();
        }
        if (in.checks() == CheckPolicy.RESET) {
            tasks.resetChecks(id);
        }
        tasks.updateCommon(id, in);
    }

    public void removeCommon(long user, long study, long session, long id, long version) {
        access.prepare(user, study, session, SET_COMMON_TASK);
        SessionAccess.version(tasks.taskVersion(session, id), version);
        tasks.removeCommon(id);
    }

    public void check(long user, long study, long session, long id, CommonTaskCheckIn in) {
        access.prepare(user, study, session, null);
        SessionAccess.version(tasks.taskVersion(session, id), in.taskVersion());
        if (in.checked()) {
            tasks.addCheck(id, user);
        } else {
            tasks.removeCheck(id, user);
        }
    }

    public void addPersonal(long user, long study, long session, PersonalTaskCreateIn in) {
        boolean assigned = in.ownerId() != null && in.ownerId() != user;
        var header = access.write(user, study, session, assigned ? List.of(in.ownerId()) : List.of(),
                assigned ? ASSIGN_PERSONAL_TASK : null);
        SessionAccess.preparing(header);
        tasks.insertPersonal(session, user, in);
    }

    public void editPersonal(long user, long study, long session, long id, PersonalTaskUpdateIn in) {
        ownedPersonal(user, study, session, id, in.version());
        tasks.updatePersonal(id, in.content());
    }

    public void removePersonal(long user, long study, long session, long id, long version) {
        ownedPersonal(user, study, session, id, version);
        tasks.removePersonal(id);
    }

    private void ownedPersonal(long user, long study, long session, long id, long version) {
        access.prepare(user, study, session, null);
        var task = tasks.personalOwner(session, id);
        SessionAccess.owner(task.ownerId(), user);
        SessionAccess.version(task.version(), version);
    }
}
