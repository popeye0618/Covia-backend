package com.covia.api.studysession;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.List;

public final class SessionInput {
    private SessionInput() {}

    public enum Recording { OFF, AUDIO, AUDIO_VIDEO }
    public enum QuestionState { PENDING, RESOLVED, ON_HOLD }
    public enum CheckPolicy { KEEP, RESET }

    public record Create(@NotBlank @Size(max=120) String title, @NotBlank @Size(max=1000) String goal,
                         @Size(max=4000) String description, LocalDateTime scheduledAt,
                         @Size(max=100) List<@NotNull @Valid Common> commonTasks,
                         @Size(max=100) List<@NotNull @Valid Personal> personalTasks) {
        public Create {
            commonTasks = commonTasks == null ? List.of() : commonTasks;
            personalTasks = personalTasks == null ? List.of() : personalTasks;
        }
    }
    public record Presentation(@NotNull @Positive Long presenterId, @NotBlank @Size(max=255) String topic) {}
    public record Plan(@NotNull @PositiveOrZero Long version, @NotBlank @Size(max=120) String title,
                       @NotBlank @Size(max=1000) String goal, @Size(max=4000) String description,
                       LocalDateTime scheduledAt, @NotNull Recording recording,
                       @NotNull @Size(max=100) List<@NotNull @Valid Presentation> presentations) {}
    public record Common(@NotBlank @Size(max=1000) String content, @Size(max=40) String activity) {}
    public record CommonEdit(@NotNull @PositiveOrZero Long version, @NotBlank @Size(max=1000) String content,
                             @Size(max=40) String activity, CheckPolicy checks) {}
    public record Check(@NotNull Boolean checked, @NotNull @PositiveOrZero Long taskVersion) {}
    public record Personal(@Positive Long ownerId, @NotBlank @Size(max=1000) String content) {}
    public record PersonalEdit(@NotNull @PositiveOrZero Long version, @NotBlank @Size(max=1000) String content) {}
    public record Text(@NotBlank @Size(max=4000) String content) {}
    public record AnswerEdit(@NotNull @PositiveOrZero Long version, @NotBlank @Size(max=4000) String content) {}
    public record QuestionEdit(@NotNull @PositiveOrZero Long version, @NotBlank @Size(max=4000) String content,
                               @NotNull QuestionState state, @Size(max=4000) String summary) {}
    public record Link(@Positive Long taskId, @NotBlank @Size(max=255) String title,
                       @NotBlank @Size(max=2048) String url) {}
    public record LinkEdit(@NotNull @PositiveOrZero Long version, @NotBlank @Size(max=255) String title,
                           @NotBlank @Size(max=2048) String url) {}
}
