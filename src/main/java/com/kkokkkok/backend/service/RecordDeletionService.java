package com.kkokkkok.backend.service;

import com.kkokkkok.backend.apiPayload.exception.ApiFailure;
import com.kkokkkok.backend.client.AnalysisClient;
import com.kkokkkok.backend.domain.EditRun;
import com.kkokkkok.backend.domain.ImageAsset;
import com.kkokkkok.backend.domain.Inspection;
import com.kkokkkok.backend.repository.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes one inspection record, or one photo with everything derived from it.
 * Protection edits made from a deleted inspection go with it, and a photo left with no inspection is deleted too.
 * Like {@link DataDeletionService}, private files are removed before the DB metadata.
 */
@Service
public class RecordDeletionService {
    private static final Set<String> FINISHED = Set.of("completed", "failed");
    private final ImageAssetRepository assets;
    private final InspectionRepository inspections;
    private final EditRunRepository edits;
    private final InspectionBatchRepository batches;
    private final InspectionBatchItemRepository items;
    private final PlaceAssetLinkRepository links;
    private final PilotOwnership ownership;
    private final AssetStorage storage;
    private final AnalysisClient analysis;
    private final TransactionTemplate transaction;

    public RecordDeletionService(ImageAssetRepository assets, InspectionRepository inspections, EditRunRepository edits,
            InspectionBatchRepository batches, InspectionBatchItemRepository items, PlaceAssetLinkRepository links,
            PilotOwnership ownership, AssetStorage storage, AnalysisClient analysis, PlatformTransactionManager manager) {
        this.assets = assets; this.inspections = inspections; this.edits = edits; this.batches = batches;
        this.items = items; this.links = links; this.ownership = ownership; this.storage = storage;
        this.analysis = analysis; this.transaction = new TransactionTemplate(manager);
    }

    /** Accepts the analysis inspection ID, or the request ID of a job the analysis server never acknowledged. */
    public void deleteInspection(UUID id) {
        Inspection inspection = inspections.findByInspectionId(id).or(() -> inspections.findById(id))
                .orElseThrow(RecordDeletionService::inspectionNotFound);
        ImageAsset asset = inspection.getAssetId() == null ? null : assets.findById(inspection.getAssetId()).orElse(null);
        if (asset == null) {
            if (ownership.current() != null) throw inspectionNotFound();
            purge(new Plan(List.of(), List.of(inspection), editsFrom(List.of(inspection))));
            return;
        }
        ownership.require(asset.getOwnerInstallationId());
        boolean lastRecord = inspections.findAllByAssetIdOrderByCreatedAtDesc(asset.getId()).stream()
                .allMatch(other -> other.getRequestId().equals(inspection.getRequestId()));
        purge(lastRecord ? planForAsset(asset) : new Plan(List.of(), List.of(inspection), editsFrom(List.of(inspection))));
    }

    public void deleteAsset(UUID assetId) {
        ImageAsset asset = assets.findById(assetId)
                .orElseThrow(() -> new ApiFailure(404, "ASSET_NOT_FOUND", "사진을 찾을 수 없습니다."));
        ownership.require(asset.getOwnerInstallationId());
        purge(planForAsset(asset));
    }

    private Plan planForAsset(ImageAsset asset) {
        List<Inspection> own = inspections.findAllByAssetIdOrderByCreatedAtDesc(asset.getId());
        Set<UUID> ownIds = analysisIds(own);
        List<EditRun> derived = edits.findAll().stream()
                .filter(e -> asset.getId().equals(e.getSourceAssetId()) || asset.getId().equals(e.getEditedAssetId())
                        || ownIds.contains(e.getInspectionId())).toList();
        return new Plan(List.of(asset), own, derived);
    }

    private List<EditRun> editsFrom(List<Inspection> source) {
        Set<UUID> ids = analysisIds(source);
        return edits.findAll().stream().filter(e -> ids.contains(e.getInspectionId())).toList();
    }

    private void purge(Plan plan) {
        // An edit's output photo and its re-inspection belong to the edit and are deleted with it.
        Map<UUID, ImageAsset> assetsById = new LinkedHashMap<>();
        Map<UUID, Inspection> inspectionsById = new LinkedHashMap<>();
        plan.assets().forEach(a -> assetsById.put(a.getId(), a));
        plan.inspections().forEach(i -> inspectionsById.put(i.getRequestId(), i));
        for (EditRun edit : plan.edits()) {
            if (!FINISHED.contains(edit.getStatus())) throw busy();
            if (edit.getEditedAssetId() == null) continue;
            assets.findById(edit.getEditedAssetId()).ifPresent(a -> assetsById.put(a.getId(), a));
            inspections.findAllByAssetIdOrderByCreatedAtDesc(edit.getEditedAssetId())
                    .forEach(i -> inspectionsById.put(i.getRequestId(), i));
        }
        List<ImageAsset> allAssets = List.copyOf(assetsById.values());
        List<Inspection> allInspections = List.copyOf(inspectionsById.values());
        for (Inspection inspection : allInspections) {
            if (FINISHED.contains(inspection.getStatus())) continue;
            // The stored status can lag behind the analysis server, so ask it before refusing.
            try {
                Object remote = analysis.get(analysisId(inspection)).get("status");
                if (!FINISHED.contains(String.valueOf(remote))) throw busy();
            } catch (ApiFailure failure) { if (failure.status != 404) throw failure; }
        }
        try {
            for (Inspection inspection : allInspections) analysis.delete(analysisId(inspection));
            for (ImageAsset asset : allAssets) storage.purge(asset.getStorageKey());
        } catch (ApiFailure failure) { throw failure; }
        catch (RuntimeException failure) {
            throw new ApiFailure(503, "DATA_DELETION_INCOMPLETE", "일부 자료를 삭제하지 못했어요. 다시 시도해 주세요.");
        }
        Set<UUID> assetIds = assetsById.keySet();
        Set<UUID> inspectionIds = analysisIds(allInspections);
        transaction.executeWithoutResult(status -> {
            links.deleteAll(links.findAll().stream().filter(l -> assetIds.contains(l.getAssetId())).toList());
            var batchItems = items.findAll().stream()
                    .filter(i -> assetIds.contains(i.getAssetId()) || inspectionIds.contains(i.getInspectionId())).toList();
            Set<UUID> batchIds = new HashSet<>();
            batchItems.forEach(i -> batchIds.add(i.getBatchId()));
            items.deleteAll(batchItems); items.flush();
            for (UUID batchId : batchIds) if (items.findAllByBatchIdOrderByPosition(batchId).isEmpty()) batches.deleteById(batchId);
            edits.deleteAll(plan.edits());
            inspections.deleteAll(allInspections);
            assets.deleteAll(allAssets);
        });
    }

    private static Set<UUID> analysisIds(List<Inspection> source) {
        Set<UUID> ids = new HashSet<>();
        for (Inspection inspection : source) ids.add(analysisId(inspection));
        return ids;
    }
    private static UUID analysisId(Inspection inspection) {
        return inspection.getInspectionId() == null ? inspection.getRequestId() : inspection.getInspectionId();
    }
    private static ApiFailure inspectionNotFound() {
        return new ApiFailure(404, "INSPECTION_NOT_FOUND", "분석 작업을 찾을 수 없습니다.");
    }
    private static ApiFailure busy() {
        return new ApiFailure(409, "DATA_IN_USE", "분석·편집이 끝난 뒤 다시 삭제해 주세요.");
    }

    private record Plan(List<ImageAsset> assets, List<Inspection> inspections, List<EditRun> edits) {}
}
