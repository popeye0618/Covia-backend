package com.covia.api.study.repository;

import com.covia.api.study.entity.Study;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface StudyRepository extends JpaRepository<Study, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Study> findFirstByLeaderUserIdAndClosedAtIsNullAndDeletedAtIsNullOrderById(Long userId);

    Optional<Study> findByIdAndDeletedAtIsNull(Long studyId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
                select s from Study s
                where s.id = :studyId and s.deletedAt is null
            """)
    Optional<Study> findAvailableForUpdate(Long studyId);

    @Query("""
            select s.id
            from Study s
            where s.publicId = :publicId
              and s.deletedAt is null
            """)
    Optional<Long> findAvailableIdByPublicId(String publicId);
}
