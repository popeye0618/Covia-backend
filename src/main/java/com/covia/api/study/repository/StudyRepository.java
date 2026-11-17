package com.covia.api.study.repository;

import com.covia.api.study.entity.Study;
import org.springframework.data.jpa.repository.JpaRepository;

public interface StudyRepository extends JpaRepository<Study, Long> {
    boolean existsByLeaderUserIdAndDeletedAtIsNull(Long userId);
}
