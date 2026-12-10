package com.kkokkkok.backend.repository;

import com.kkokkkok.backend.domain.EditRun;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EditRunRepository extends JpaRepository<EditRun, UUID> {
    /**
     * The newest edit of a photo that was made from the given inspection of it and is not a mock: its
     * cue ids are ids of that inspection, so they mean nothing against another inspection of the photo.
     */
    Optional<EditRun> findFirstBySourceAssetIdAndInspectionIdAndStatusAndMockFalseOrderByCreatedAtDesc(
            UUID sourceAssetId, UUID inspectionId, String status);
}
