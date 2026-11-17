package com.covia.api.study.repository;

import com.covia.api.study.entity.StudyMember;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.List;

public interface StudyMemberRepository extends JpaRepository<StudyMember, Long> {

    @Query("""
            select m from StudyMember m join fetch m.study s left join fetch s.permissions
            where m.userId = :userId and m.memberStatus = ACTIVE and s.deletedAt is null
              and exists (select u.id from User u where u.id = m.userId and u.status = ACTIVE)
              and (:studyId is null or s.id = :studyId)
            order by s.id
            """)
    List<StudyMember> findVisible(Long userId, Long studyId);

    @Modifying
    @Query("""
            update StudyMember m set m.memberStatus = LEFT, m.leftAt = :withdrawnAt
            where m.userId = :userId and m.memberStatus = ACTIVE
              and m.study.id in (select s.id from Study s where s.deletedAt is null)
            """)
    int leaveActiveStudies(Long userId, LocalDateTime withdrawnAt);
}
