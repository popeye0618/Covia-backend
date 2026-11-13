package com.covia.api.workspace.repository;

import com.covia.api.workspace.entity.Workspace;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface WorkspaceRepository extends JpaRepository<Workspace, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select w
            from Workspace w
            where w.ownerUserId = :userId
              and w.closedAt is null
              and w.deletedAt is null
            order by w.id
            """)
    List<Workspace> findOpenOwnedForUpdate(@Param("userId") Long userId);
}
