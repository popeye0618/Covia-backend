package com.covia.api.studysession.controller;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.studysession.dto.CommonTaskCheckIn;
import com.covia.api.studysession.dto.CommonTaskCreateIn;
import com.covia.api.studysession.dto.CommonTaskUpdateIn;
import com.covia.api.studysession.dto.PersonalTaskCreateIn;
import com.covia.api.studysession.dto.PersonalTaskUpdateIn;
import com.covia.api.studysession.service.PreparationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/studies/{studyId}/sessions/{sessionId}")
public class PreparationController {
    private final PreparationService preparation;

    @PostMapping("/common-tasks")
    public ResponseEntity<ApiResponse<Void>> addCommon(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody CommonTaskCreateIn input) {
        preparation.addCommon(caller.getUserId(), studyId, sessionId, input);
        return ApiResponse.ok();
    }

    @PutMapping("/common-tasks/{id}")
    public ResponseEntity<ApiResponse<Void>> editCommon(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long id, @Valid @RequestBody CommonTaskUpdateIn input) {
        preparation.editCommon(caller.getUserId(), studyId, sessionId, id, input);
        return ApiResponse.ok();
    }

    @DeleteMapping("/common-tasks/{id}")
    public ResponseEntity<ApiResponse<Void>> removeCommon(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long id, @RequestParam long version) {
        preparation.removeCommon(caller.getUserId(), studyId, sessionId, id, version);
        return ApiResponse.ok();
    }

    @PutMapping("/common-tasks/{id}/checks/me")
    public ResponseEntity<ApiResponse<Void>> check(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long id, @Valid @RequestBody CommonTaskCheckIn input) {
        preparation.check(caller.getUserId(), studyId, sessionId, id, input);
        return ApiResponse.ok();
    }

    @PostMapping("/personal-tasks")
    public ResponseEntity<ApiResponse<Void>> addPersonal(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody PersonalTaskCreateIn input) {
        preparation.addPersonal(caller.getUserId(), studyId, sessionId, input);
        return ApiResponse.ok();
    }

    @PutMapping("/personal-tasks/{id}")
    public ResponseEntity<ApiResponse<Void>> editPersonal(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long id, @Valid @RequestBody PersonalTaskUpdateIn input) {
        preparation.editPersonal(caller.getUserId(), studyId, sessionId, id, input);
        return ApiResponse.ok();
    }

    @DeleteMapping("/personal-tasks/{id}")
    public ResponseEntity<ApiResponse<Void>> removePersonal(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long id, @RequestParam long version) {
        preparation.removePersonal(caller.getUserId(), studyId, sessionId, id, version);
        return ApiResponse.ok();
    }
}
