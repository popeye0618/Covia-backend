package com.covia.api.studysession.dto;

import java.util.List;

public record CommonTaskOut(
        long id,
        String content,
        String activity,
        long version,
        List<Long> checkedBy
) {
}
