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
@RequestMapping("/api/studies/{studyId}/sessions/{sessionId}/questions")
public class DiscussionController {
    private final DiscussionService discussion;

    @PostMapping
    public ResponseEntity<ApiResponse<Void>> ask(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @Valid @RequestBody Text input) {
        discussion.ask(caller.getUserId(), studyId, sessionId, input);
        return ApiResponse.ok();
    }

    @PutMapping("/{question}")
    public ResponseEntity<ApiResponse<Void>> update(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long question, @Valid @RequestBody QuestionEdit input) {
        discussion.update(caller.getUserId(), studyId, sessionId, question, input);
        return ApiResponse.ok();
    }

    @PostMapping("/{question}/answers")
    public ResponseEntity<ApiResponse<Void>> answer(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long question, @Valid @RequestBody Text input) {
        discussion.answer(caller.getUserId(), studyId, sessionId, question, input);
        return ApiResponse.ok();
    }

    @PutMapping("/{question}/answers/{answer}")
    public ResponseEntity<ApiResponse<Void>> editAnswer(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long question, @PathVariable long answer, @Valid @RequestBody AnswerEdit input) {
        discussion.editAnswer(caller.getUserId(), studyId, sessionId, question, answer, input);
        return ApiResponse.ok();
    }

    @DeleteMapping("/{question}/answers/{answer}")
    public ResponseEntity<ApiResponse<Void>> removeAnswer(
            @AuthenticationPrincipal LoginUserDetails caller, @PathVariable long studyId,
            @PathVariable long sessionId, @PathVariable long question, @PathVariable long answer, @RequestParam long version) {
        discussion.removeAnswer(caller.getUserId(), studyId, sessionId, question, answer, version);
        return ApiResponse.ok();
    }
}
