package com.covia.api.study.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;

@Entity
@Table(name = "study_guests")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StudyGuest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private Long studyId;

    @Column(nullable = false, updatable = false, length = 255)
    private String email;

    @Column(nullable = false, length = 255)
    private String passwordHash;

    @Column(nullable = false, length = 100)
    private String displayName;

    @Column(nullable = false, updatable = false)
    private LocalDateTime emailVerifiedAt;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    /**
     * 초대와 이메일 소유 확인을 마친 서비스에서 호출한다.
     * passwordHash에는 PasswordEncoder로 해시한 값만 전달한다.
     */
    public static StudyGuest createVerified(
            Long studyId,
            String email,
            String passwordHash,
            String displayName,
            LocalDateTime emailVerifiedAt
    ) {
        StudyGuest guest = new StudyGuest();

        guest.studyId = Objects.requireNonNull(studyId);
        guest.email = Objects.requireNonNull(email)
                .strip()
                .toLowerCase(Locale.ROOT);
        guest.passwordHash = Objects.requireNonNull(passwordHash);
        guest.displayName = Objects.requireNonNull(displayName).strip();
        guest.emailVerifiedAt = Objects.requireNonNull(emailVerifiedAt)
                .truncatedTo(ChronoUnit.MICROS);
        guest.createdAt = LocalDateTime.now()
                .truncatedTo(ChronoUnit.MICROS);

        return guest;
    }
}
