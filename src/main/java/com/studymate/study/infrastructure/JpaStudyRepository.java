package com.studymate.study.infrastructure;

import com.studymate.study.domain.Study;
import com.studymate.study.domain.StudyStatus;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface JpaStudyRepository extends JpaRepository<Study, UUID> {

    Optional<Study> findByIdAndDeletedAtIsNull(UUID id);

    Page<Study> findAllByDeletedAtIsNull(Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Study s where s.id = :id and s.deletedAt is null")
    Optional<Study> findByIdForUpdate(@Param("id") UUID id);

    boolean existsByLeaderMemberIdAndDeletedAtIsNullAndStatusNot(
            UUID leaderMemberId,
            StudyStatus status
    );
}
