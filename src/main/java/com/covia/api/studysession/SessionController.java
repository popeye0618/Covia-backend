package com.covia.api.studysession;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import java.util.UUID;
import static com.covia.api.studysession.SessionInput.*;
import static com.covia.api.studysession.SessionView.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/studies/{studyId}/sessions")
public class SessionController {
    private final SessionService sessions;

    @GetMapping
    public ResponseEntity<ApiResponse<List<Header>>> list(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, sessions.list(caller.getUserId(), studyId));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<Header>> create(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Create input) {
        return ApiResponse.ok(CommonSuccessCode.CREATED, null, sessions.create(caller.getUserId(), studyId, key, input));
    }

    @GetMapping("/{sessionId}")
    public ResponseEntity<ApiResponse<Detail>> detail(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, sessions.detail(caller.getUserId(), studyId, sessionId));
    }

    @PutMapping("/{sessionId}")
    public ResponseEntity<ApiResponse<Void>> edit(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody Plan input) {
        sessions.edit(caller.getUserId(), studyId, sessionId, input);
        return ApiResponse.ok();
    }

    @PostMapping("/{sessionId}/start")
    public ResponseEntity<ApiResponse<Header>> start(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, sessions.start(caller.getUserId(), studyId, sessionId));
    }

    @PostMapping("/{sessionId}/end")
    public ResponseEntity<ApiResponse<Header>> end(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, sessions.end(caller.getUserId(), studyId, sessionId));
    }
}
