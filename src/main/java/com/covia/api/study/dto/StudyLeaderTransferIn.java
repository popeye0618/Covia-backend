package com.covia.api.study.dto;

import com.fasterxml.jackson.annotation.JsonSetter;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public final class StudyLeaderTransferIn extends StudyLeaderVersionIn {
    @NotNull @Positive
    private Long newLeaderUserId;

    public Long newLeaderUserId() {
        return newLeaderUserId;
    }

    @JsonSetter("newLeaderUserId")
    public void setNewLeaderUserId(Object value) {
        newLeaderUserId = readInteger("newLeaderUserId", newLeaderUserId, value);
    }
}
