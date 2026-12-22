package com.covia.api.studysession.dto;

import com.covia.api.studysession.enums.QuestionState;

import java.util.List;

public record QuestionOut(
        long id,
        long authorId,
        String content,
        QuestionState state,
        String summary,
        long version,
        List<AnswerOut> answers
) {
}
