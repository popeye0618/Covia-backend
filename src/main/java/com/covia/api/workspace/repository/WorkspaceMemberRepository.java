package com.covia.api.workspace.repository;

import com.covia.api.workspace.entity.WorkspaceMember;
import com.covia.api.workspace.enums.WorkspaceMemberStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface WorkspaceMemberRepository extends JpaRepository<WorkspaceMember, Long> {

    @Query("""
            select wm
            from WorkspaceMember wm
            join fetch wm.workspace w
            where wm.userId = :userId
                and wm.memberStatus = :memberStatus
                and w.deletedAt is null
            order by w.id asc
            """)
    List<WorkspaceMember> findAllWithWorkspace(
            @Param("userId") Long userId,
            @Param("memberStatus") WorkspaceMemberStatus memberStatus
    );
}
