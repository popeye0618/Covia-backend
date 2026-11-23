package com.covia.api.studysession;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.response.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import static com.covia.api.studysession.SessionInput.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/studies/{studyId}/sessions/{sessionId}")
public class PreparationController {
    private final PreparationService preparation;

    @PostMapping("/common-tasks")
    public ResponseEntity<ApiResponse<Void>> addCommon(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody Common input) {
        preparation.addCommon(caller.getUserId(), studyId, sessionId, input);
        return ApiResponse.ok();
    }

    @PutMapping("/common-tasks/{id}")
    public ResponseEntity<ApiResponse<Void>> editCommon(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long id, @Valid @RequestBody CommonEdit input) {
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
            @PathVariable long sessionId, @PathVariable long id, @Valid @RequestBody Check input) {
        preparation.check(caller.getUserId(), studyId, sessionId, id, input);
        return ApiResponse.ok();
    }

    @PostMapping("/personal-tasks")
    public ResponseEntity<ApiResponse<Void>> addPersonal(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody Personal input) {
        preparation.addPersonal(caller.getUserId(), studyId, sessionId, input);
        return ApiResponse.ok();
    }

    @PutMapping("/personal-tasks/{id}")
    public ResponseEntity<ApiResponse<Void>> editPersonal(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long id, @Valid @RequestBody PersonalEdit input) {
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
