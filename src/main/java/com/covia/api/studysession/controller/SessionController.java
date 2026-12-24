package com.covia.api.studysession.controller;

import com.covia.api.auth.security.LoginUserDetails;
import com.covia.api.global.response.ApiResponse;
import com.covia.api.global.response.CommonSuccessCode;
import com.covia.api.studysession.dto.SessionCreateIn;
import com.covia.api.studysession.dto.SessionDetailOut;
import com.covia.api.studysession.dto.SessionHeaderOut;
import com.covia.api.studysession.dto.SessionJoinIn;
import com.covia.api.studysession.dto.SessionJoinOut;
import com.covia.api.studysession.dto.SessionLeaveIn;
import com.covia.api.studysession.dto.SessionPlanUpdateIn;
import com.covia.api.studysession.service.LiveJoinService;
import com.covia.api.studysession.service.SessionLiveEntryService;
import com.covia.api.studysession.service.SessionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/studies/{studyId}/sessions")
public class SessionController {
    private final SessionService sessions;
    private final LiveJoinService liveJoin;
    private final SessionLiveEntryService liveEntry;

    @GetMapping
    public ResponseEntity<ApiResponse<List<SessionHeaderOut>>> list(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, sessions.list(caller.getUserId(), studyId));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<SessionHeaderOut>> create(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody SessionCreateIn input) {
        return ApiResponse.ok(CommonSuccessCode.CREATED, null, sessions.create(caller.getUserId(), studyId, key, input));
    }

    @GetMapping("/{sessionId}")
    public ResponseEntity<ApiResponse<SessionDetailOut>> detail(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, sessions.detail(caller.getUserId(), studyId, sessionId));
    }

    @PutMapping("/{sessionId}")
    public ResponseEntity<ApiResponse<Void>> edit(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody SessionPlanUpdateIn input) {
        sessions.edit(caller.getUserId(), studyId, sessionId, input);
        return ApiResponse.ok();
    }

    @PostMapping("/{sessionId}/start")
    public ResponseEntity<ApiResponse<SessionHeaderOut>> start(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, sessions.start(caller.getUserId(), studyId, sessionId));
    }

    @PostMapping("/{sessionId}/live/join")
    public ResponseEntity<ApiResponse<SessionJoinOut>> join(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody SessionJoinIn input) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, liveJoin.join(caller.getUserId(), studyId, sessionId, input));
    }

    @PostMapping("/{sessionId}/live/leave")
    public ResponseEntity<ApiResponse<Void>> leave(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody SessionLeaveIn input) {
        liveEntry.leave(caller.getUserId(), studyId, sessionId, input.reservationId());
        return ApiResponse.ok();
    }

    @DeleteMapping("/{sessionId}/live/participants/{userId}")
    public ResponseEntity<ApiResponse<Void>> removeParticipant(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long userId) {
        liveEntry.removeParticipant(caller.getUserId(), studyId, sessionId, userId);
        return ApiResponse.ok();
    }

    @PostMapping("/{sessionId}/end")
    public ResponseEntity<ApiResponse<SessionHeaderOut>> end(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId) {
        return ApiResponse.ok(CommonSuccessCode.OK, null, sessions.end(caller.getUserId(), studyId, sessionId));
    }
}
