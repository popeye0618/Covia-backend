package com.covia.api.study.repository;

import com.covia.api.study.dto.StudyInviteOut;
import com.covia.api.study.entity.StudyInvite;
import com.covia.api.study.entity.StudyMember;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface StudyInviteRepository extends JpaRepository<StudyInvite, Long> {

    Optional<StudyInvite> findByTokenHashAndRecipientEmailIsNotNull(String tokenHash);

    @Query("select i.studyId from StudyInvite i where i.tokenHash = :tokenHash and i.recipientEmail is not null")
    Optional<Long> findStudyIdByTokenHash(String tokenHash);

    @Query("select i.studyId from StudyInvite i where i.id = :inviteId and i.recipientEmail is not null")
    Optional<Long> findStudyIdByInviteId(Long inviteId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from StudyInvite i where i.tokenHash = :tokenHash and i.recipientEmail is not null")
    Optional<StudyInvite> findByTokenHashForUpdate(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from StudyInvite i where i.id = :inviteId and i.recipientEmail is not null")
    Optional<StudyInvite> findByIdForUpdate(Long inviteId);

    @Query("""
            select new com.covia.api.study.dto.StudyInviteOut(
                i.id, s.id, s.title, sender.id, sender.displayName, i.recipientEmail,
                i.createdAt, i.expiresAt)
            from StudyInvite i join Study s on s.id = i.studyId
                join User sender on sender.id = i.issuedByUserId
            where s.id = :studyId and s.deletedAt is null and s.closedAt is null
                and i.issuedByUserId = s.leaderUserId and i.leaderVersion = s.leaderVersion
                and i.recipientEmail is not null and i.usedAt is null and i.revokedAt is null
            order by i.createdAt desc, i.id desc
            """)
    List<StudyInviteOut> findSent(Long studyId);

    @Query("""
            select new com.covia.api.study.dto.StudyInviteOut(
                i.id, s.id, s.title, sender.id, sender.displayName, i.recipientEmail,
                i.createdAt, i.expiresAt)
            from StudyInvite i join Study s on s.id = i.studyId
                join User sender on sender.id = i.issuedByUserId
            where s.deletedAt is null and s.closedAt is null
                and i.issuedByUserId = s.leaderUserId and i.leaderVersion = s.leaderVersion
                and i.usedAt is null and i.revokedAt is null
                and i.recipientEmail in (
                    select a.providerSubject from AuthIdentity a join a.user recipient
                    where recipient.id = :userId and recipient.status = ACTIVE
                        and a.provider = EMAIL and a.status = ACTIVE
                )
            order by i.createdAt desc, i.id desc
            """)
    List<StudyInviteOut> findReceived(Long userId);

    @Query("""
            select m.memberStatus from StudyMember m join User u on u.id = m.userId
                join AuthIdentity a on a.user.id = u.id
            where m.study.id = :studyId
                and ((m.memberStatus = ACTIVE and u.status = ACTIVE)
                    or (m.memberStatus = REMOVED and u.status <> WITHDRAWN))
                and a.provider = EMAIL and a.status = ACTIVE and a.providerSubject = :email
            """)
    Optional<StudyMember.Status> findRecipientMemberStatus(Long studyId, String email);

    @Modifying
    @Query("""
            update StudyInvite i set i.usedAt = :acceptedAt, i.usedByUserId = :userId
            where i.studyId = :studyId and i.usedAt is null and i.revokedAt is null
                and exists (select s.id from Study s where s.id = i.studyId
                    and s.closedAt is null and s.deletedAt is null
                    and s.leaderUserId = i.issuedByUserId and s.leaderVersion = i.leaderVersion)
                and i.recipientEmail in (
                    select a.providerSubject from AuthIdentity a join a.user recipient
                    where recipient.id = :userId and recipient.status = ACTIVE
                        and a.provider = EMAIL and a.status = ACTIVE
                )
            """)
    int acceptForMember(Long studyId, Long userId, Instant acceptedAt);

    @Modifying
    @Query("""
            update StudyInvite i set i.revokedAt = :revokedAt
            where i.id = :inviteId and i.usedAt is null and i.revokedAt is null
            """)
    int cancelFailedDelivery(Long inviteId, Instant revokedAt);
}
