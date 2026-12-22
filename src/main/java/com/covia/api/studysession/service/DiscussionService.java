package com.covia.api.studysession.service;

import com.covia.api.studysession.dto.AnswerUpdateIn;
import com.covia.api.studysession.dto.DiscussionTextIn;
import com.covia.api.studysession.dto.QuestionUpdateIn;
import com.covia.api.studysession.repository.DiscussionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
public class DiscussionService {
    private final SessionAccess access;
    private final DiscussionRepository discussion;

    public void ask(long user, long study, long session, DiscussionTextIn in) {
        access.discuss(user, study, session);
        discussion.insertQuestion(session, user, in.content());
    }

    public void update(long user, long study, long session, long question, QuestionUpdateIn in) {
        access.discuss(user, study, session);
        var current = discussion.questionOwner(session, question);
        SessionAccess.owner(current.ownerId(), user);
        SessionAccess.version(current.version(), in.version());
        discussion.updateQuestion(question, in);
    }

    public void answer(long user, long study, long session, long question, DiscussionTextIn in) {
        access.discuss(user, study, session);
        discussion.questionOwner(session, question);
        discussion.insertAnswer(question, user, in.content());
    }

    public void editAnswer(long user, long study, long session, long question, long answer, AnswerUpdateIn in) {
        ownedAnswer(user, study, session, question, answer, in.version());
        discussion.updateAnswer(answer, in.content());
    }

    public void removeAnswer(long user, long study, long session, long question, long answer, long version) {
        ownedAnswer(user, study, session, question, answer, version);
        discussion.removeAnswer(answer);
    }

    private void ownedAnswer(long user, long study, long session, long question, long answer, long version) {
        access.discuss(user, study, session);
        discussion.questionOwner(session, question);
        var current = discussion.answerOwner(question, answer);
        SessionAccess.owner(current.ownerId(), user);
        SessionAccess.version(current.version(), version);
    }
}
