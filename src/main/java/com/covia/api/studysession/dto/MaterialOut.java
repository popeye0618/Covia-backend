package com.covia.api.studysession.dto;

public record MaterialOut(
        long id,
        Long taskId,
        String title,
        String url,
        Long sizeBytes,
        long version
) {
}
