package com.covia.api.studysession.dto;

import java.util.List;

public record SessionDetailOut(
        SessionHeaderOut session,
        List<SessionPresentation> presentations,
        List<CommonTaskOut> commonTasks,
        List<PersonalTaskOut> personalTasks,
        List<MaterialOut> materials,
        List<QuestionOut> questions
) {
}
