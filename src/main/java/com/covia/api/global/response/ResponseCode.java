package com.covia.api.global.response;

import org.springframework.http.HttpStatus;

public interface ResponseCode {
    String getCode();
    HttpStatus getHttpStatus();
    String getDefaultMessage();
}
