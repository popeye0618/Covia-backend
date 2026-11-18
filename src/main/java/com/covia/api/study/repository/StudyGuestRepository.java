package com.covia.api.study.repository;

import com.covia.api.study.entity.StudyGuest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface StudyGuestRepository extends JpaRepository<StudyGuest, Long> {

    Optional<StudyGuest> findByStudyIdAndEmail(Long studyId, String email);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from StudyGuest g
            where g.studyId = :studyId
            """)
    int deleteAccountsByStudyId(@Param("studyId") Long studyId);
}
