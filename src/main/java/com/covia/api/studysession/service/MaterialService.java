package com.covia.api.studysession.service;

import com.covia.api.study.api.SessionStudyAccess;
import com.covia.api.studysession.dto.MaterialLinkCreateIn;
import com.covia.api.studysession.dto.MaterialLinkUpdateIn;
import com.covia.api.studysession.error.SessionErrorCode;
import com.covia.api.studysession.repository.MaterialRepository;
import com.covia.api.studysession.repository.MaterialRepository.Entry;
import com.covia.api.studysession.repository.PreparationRepository;
import com.covia.api.studysession.repository.StudySessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import static com.covia.api.study.enums.StudyAction.EDIT_SESSION;
import static com.covia.api.study.enums.StudyAction.SET_COMMON_TASK;

@Service
@RequiredArgsConstructor
@Transactional
public class MaterialService {
    private final MaterialRepository materials;
    private final SessionStudyAccess studies;
    private final SessionAccess access;
    private final StudySessionRepository sessions;
    private final PreparationRepository tasks;

    public record Upload(long user, long study, long session, Long task, Long replacing, Long version, String key) {}

    @Transactional(readOnly = true)
    public Entry download(long user, long study, long session, long id) {
        studies.detail(user, study);
        sessions.header(study, session);
        var result = materials.entry(session, id);
        if (result.objectKey() == null) {
            throw SessionErrorCode.MISSING.failure();
        }
        return result;
    }

    private void authorizeNew(long user, long study, long session, Long task) {
        access.prepare(user, study, session, task == null ? EDIT_SESSION : SET_COMMON_TASK);
        if (task != null) {
            tasks.taskVersion(session, task);
        }
    }

    private Entry authorizeExisting(long user, long study, long session, long id, long version) {
        var membership = studies.lockForSession(user, study, List.of());
        SessionAccess.preparing(sessions.header(study, session));
        var item = materials.entry(session, id);
        SessionAccess.require(membership, item.taskId() == null ? EDIT_SESSION : SET_COMMON_TASK);
        SessionAccess.version(item.version(), version);
        return item;
    }

    public void link(long user, long study, long session, MaterialLinkCreateIn in) {
        authorizeNew(user, study, session, in.taskId());
        materials.insertLink(session, in.taskId(), in.title().strip(), url(in.url()));
    }

    public void editLink(long user, long study, long session, long id, MaterialLinkUpdateIn in) {
        var existing = authorizeExisting(user, study, session, id, in.version());
        if (existing.objectKey() != null) {
            throw SessionErrorCode.MISSING.failure();
        }
        materials.updateLink(id, in.title().strip(), url(in.url()));
    }

    private static String url(String raw) {
        try {
            var uri = URI.create(raw.strip());
            if (uri.getHost() != null && uri.getUserInfo() == null &&
                    ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) return uri.toString();
        } catch (IllegalArgumentException ignored) { }
        throw SessionErrorCode.BAD_LINK.failure();
    }

    private void capacity(long session) {
        long count = materials.countFiles(session);
        if (count >= 20) {
            throw SessionErrorCode.FILE_LIMIT.failure();
        }
    }

    public Upload reserve(long user, long study, long session, Long task, Long replacing, Long version) {
        if (replacing == null) {
            authorizeNew(user, study, session, task);
            capacity(session);
        } else {
            var old = authorizeExisting(user, study, session, replacing, version);
            if (old.objectKey() == null) {
                throw SessionErrorCode.MISSING.failure();
            }
            task = old.taskId();
        }
        String key = "study-materials/" + UUID.randomUUID();
        materials.reserveObject(key);
        return new Upload(user, study, session, task, replacing, version, key);
    }

    public void publish(Upload upload, String name, String type, long bytes) {
        long materialId;
        if (upload.replacing() == null) {
            authorizeNew(upload.user(), upload.study(), upload.session(), upload.task());
            capacity(upload.session());
            materialId = materials.insertFile(upload.session(), upload.task(), upload.key(), name, type, bytes);
        } else {
            var old = authorizeExisting(upload.user(), upload.study(), upload.session(), upload.replacing(), upload.version());
            materials.retireObject(old.objectKey());
            materials.replaceFile(old.id(), upload.key(), name, type, bytes);
            materialId = old.id();
        }
        boolean attached = materials.attachObject(materialId, upload.key());
        if (!attached) {
            throw SessionErrorCode.FILE_UNAVAILABLE.failure();
        }
    }

    public void abandon(String key, boolean storageAttempted) {
        materials.abandon(key, storageAttempted);
    }

    public void remove(long user, long study, long session, long id, long version) {
        authorizeExisting(user, study, session, id, version);
        materials.remove(id);
    }
}
