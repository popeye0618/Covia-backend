package com.covia.api.auth.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.Locale;

    public record SignupIn(

        @NotBlank(message = "이메일을 입력해주세요.")
        @Email(message = "올바른 이메일 형식이 아닙니다.")
        @Size(max = 255, message = "이메일은 255자 이하여야 합니다.")
        String email,

        @NotBlank(message = "비밀번호를 입력해주세요.")
        @Size(min = 8, max = 72, message = "비밀번호는 8~72자여야 합니다.")
        @Pattern(
                regexp = "^(?=.*[A-Za-z])(?=.*[0-9])[\\x21-\\x7E]+$",
                message = "비밀번호는 영문과 숫자를 포함해야 하며, "
                        + "공백 없는 영문·숫자·특수문자만 사용할 수 있습니다."
        )
        String password,

        @NotBlank(message = "닉네임을 입력해주세요.")
        @Size(max = 100, message = "닉네임은 100자 이하여야 합니다.")
        String displayName
) {
    public SignupIn {
        if (email != null) {
            email = email.strip().toLowerCase(Locale.ROOT);
        }

        if (displayName != null) {
            displayName = displayName.strip();
        }
    }
}
