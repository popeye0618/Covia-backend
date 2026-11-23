package com.covia.api.studysession;

import java.time.LocalDateTime;
import java.util.List;
import static com.covia.api.studysession.SessionInput.*;

public final class SessionView {
    private SessionView() {}
    public enum Status { PREPARING, IN_PROGRESS, ENDED }

    public record Header(long id, int sessionNo, String title, String goal, String description,
                         LocalDateTime scheduledAt, Status status, Recording recording, long version,
                         LocalDateTime startedAt, LocalDateTime endedAt) {}
    public record CommonTask(long id, String content, String activity, long version, List<Long> checkedBy) {}
    public record PersonalTask(long id, long ownerId, long createdBy, String content, long version) {}
    public record Material(long id, Long taskId, String title, String url, Long sizeBytes, long version) {}
    public record Answer(long id, long questionId, long authorId, String content, long version) {}
    public record Question(long id, long authorId, String content, QuestionState state, String summary,
                           long version, List<Answer> answers) {}
    public record Detail(Header session, List<Presentation> presentations, List<CommonTask> commonTasks,
                         List<PersonalTask> personalTasks, List<Material> materials, List<Question> questions) {}
}
