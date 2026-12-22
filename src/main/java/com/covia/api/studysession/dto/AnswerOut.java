package com.covia.api.studysession.dto;

public record AnswerOut(
        long id,
        long questionId,
        long authorId,
        String content,
        long version
) {
}
