package com.covia.api.studysession.controller;

import com.covia.api.global.response.ApiResponse;
import com.covia.api.studysession.service.LiveEventService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class LiveWebhookController {
    private final LiveEventService events;

    @PostMapping("/api/livekit/webhook")
    public ResponseEntity<ApiResponse<Void>> receive(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody(required = false) String body) {
        events.handle(authorization, body);
        return ApiResponse.ok();
    }
}
