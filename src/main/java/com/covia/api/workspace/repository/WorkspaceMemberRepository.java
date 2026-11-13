package com.covia.api.workspace.repository;

import com.covia.api.workspace.entity.WorkspaceMember;
import com.covia.api.workspace.enums.WorkspaceMemberStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface WorkspaceMemberRepository extends JpaRepository<WorkspaceMember, Long> {

    @Query("""
            select wm
            from WorkspaceMember wm
            join fetch wm.workspace w
            where wm.userId = :userId
                and wm.memberStatus = :memberStatus
                and w.deletedAt is null
                and exists (
                    select u.id from User u
                    where u.id = wm.userId and u.status = com.covia.api.user.enums.UserStatus.ACTIVE
                )
            order by w.id asc
            """)
    List<WorkspaceMember> findAllWithWorkspace(
            @Param("userId") Long userId,
            @Param("memberStatus") WorkspaceMemberStatus memberStatus
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select m
            from WorkspaceMember m
            where m.workspace.id = :workspaceId
              and m.userId = :userId
              and m.memberStatus = :status
            """)
    Optional<WorkspaceMember> findMemberForUpdate(
            @Param("workspaceId") Long workspaceId,
            @Param("userId") Long userId,
            @Param("status") WorkspaceMemberStatus status
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select m
            from WorkspaceMember m
            join fetch m.workspace w
            where w.closedAt is null
              and w.deletedAt is null
              and m.userId = :userId
              and m.memberStatus = :status
            order by m.workspace.id
            """)
    List<WorkspaceMember> findOpenMembershipsForUpdate(
            @Param("userId") Long userId,
            @Param("status") WorkspaceMemberStatus status
    );
}
