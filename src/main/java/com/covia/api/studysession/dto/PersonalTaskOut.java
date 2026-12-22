package com.covia.api.studysession.dto;

public record PersonalTaskOut(
        long id,
        long ownerId,
        long createdBy,
        String content,
        long version
) {
}
