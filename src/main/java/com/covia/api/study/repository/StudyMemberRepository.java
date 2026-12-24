package com.covia.api.study.repository;

import com.covia.api.study.dto.StudyMemberOut;
import com.covia.api.study.dto.StudyRemovedMemberOut;
import com.covia.api.study.entity.StudyMember;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface StudyMemberRepository extends JpaRepository<StudyMember, Long> {

    @Query("""
            select m from StudyMember m join fetch m.study s left join fetch s.permissions
            where m.userId = :userId and m.memberStatus = ACTIVE and s.deletedAt is null
              and exists (select u.id from User u where u.id = m.userId and u.status = ACTIVE)
              and (:studyId is null or s.id = :studyId)
            order by s.id
            """)
    List<StudyMember> findVisible(Long userId, Long studyId);

    @Query("""
            select new com.covia.api.study.dto.StudyMemberOut(
                m.id, m.userId, u.displayName, m.memberRole, m.joinedAt, s.leaderUserId)
            from StudyMember m join m.study s join User u on u.id = m.userId
            where s.id = :studyId and s.deletedAt is null
              and m.memberStatus = ACTIVE and u.status = ACTIVE
              and exists (
                  select viewer.id from StudyMember viewer join User account on account.id = viewer.userId
                  where viewer.study.id = s.id and viewer.userId = :userId
                    and viewer.memberStatus = ACTIVE and account.status = ACTIVE
              )
            order by case when m.userId = s.leaderUserId then 0
                          when m.memberRole = OPERATOR then 1 else 2 end,
                     m.joinedAt, m.id
            """)
    List<StudyMemberOut> findVisibleMembers(Long userId, Long studyId);

    @Query("""
            select new com.covia.api.study.dto.StudyRemovedMemberOut(m.userId, u.displayName, m.leftAt)
            from StudyMember m join User u on u.id = m.userId
            where m.study.id = :studyId and m.memberStatus = REMOVED and u.status <> WITHDRAWN
            order by m.leftAt desc, m.id desc
            """)
    List<StudyRemovedMemberOut> findRemovedMembers(Long studyId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select m from StudyMember m join User u on u.id = m.userId
            where m.study.id = :studyId and m.userId = :userId
              and m.memberStatus = REMOVED and u.status <> WITHDRAWN
            """)
    Optional<StudyMember> findRemovedForUpdate(Long userId, Long studyId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select m from StudyMember m join fetch m.study s
            where s.id = :studyId and s.deletedAt is null
              and m.userId = :userId and m.memberStatus = ACTIVE
            """)
    Optional<StudyMember> findActiveForUpdate(Long userId, Long studyId);

    @Query("""
            select s.id from StudyMember m join m.study s
            where m.userId = :userId and m.memberStatus = ACTIVE and s.deletedAt is null
            """)
    List<Long> findActiveStudyIds(Long userId);

    @Modifying
    @Query("""
            update StudyMember m set m.memberStatus = LEFT, m.leftAt = :withdrawnAt
            where m.userId = :userId and m.memberStatus = ACTIVE
              and m.study.id in (select s.id from Study s where s.deletedAt is null)
            """)
    int leaveActiveStudies(Long userId, LocalDateTime withdrawnAt);

    Optional<StudyMember> findByStudy_IdAndUserId(Long studyId, Long userId);

    Optional<StudyMember> findByStudy_IdAndGuestId(Long studyId, Long guestId);

    @Modifying(flushAutomatically = true)
    @Query("""
            delete from StudyMember m
            where m.study.id = :studyId
              and m.guestId is not null
            """)
    int deleteGuestMembershipsByStudyId(
            @Param("studyId") Long studyId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select m
            from StudyMember m
            join fetch m.study s
            where s.id = :studyId
              and s.deletedAt is null
              and m.id = :memberId
              and m.guestId = :guestId
              and m.memberStatus = ACTIVE
              and exists (
                  select g.id
                  from StudyGuest g
                  where g.id = m.guestId
                    and g.studyId = s.id
              )
            """)
    Optional<StudyMember> findActiveGuestForUpdate(
            Long studyId,
            Long guestId,
            Long memberId
    );

    @Query("""
            select count(m) > 0
            from StudyMember m
            join m.study s
            where s.id = :studyId
              and s.deletedAt is null
              and m.id = :memberId
              and m.guestId = :guestId
              and m.memberStatus = ACTIVE
              and exists (
                  select g.id
                  from StudyGuest g
                  where g.id = m.guestId
                    and g.studyId = s.id
              )
            """)
    boolean existsActiveGuest(
            Long studyId,
            Long guestId,
            Long memberId
    );

    @Query("""
            select distinct m
            from StudyMember m
            join fetch m.study s
            left join fetch s.permissions
            where s.id = :studyId
              and s.deletedAt is null
              and m.id = :memberId
              and m.guestId = :guestId
              and m.memberStatus = ACTIVE
              and exists (
                  select g.id
                  from StudyGuest g
                  where g.id = m.guestId
                    and g.studyId = s.id
              )
            """)
    Optional<StudyMember> findVisibleGuest(
            Long studyId,
            Long guestId,
            Long memberId
    );
}
