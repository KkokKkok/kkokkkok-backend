package com.kkokkkok.backend.service;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import com.kkokkkok.backend.apiPayload.exception.ApiFailure;
import com.kkokkkok.backend.domain.CumulativeRun;
import com.kkokkkok.backend.domain.ImageAsset;
import com.kkokkkok.backend.domain.Inspection;
import com.kkokkkok.backend.domain.PlaceAssetLink;
import com.kkokkkok.backend.domain.SensitivePlace;
import com.kkokkkok.backend.repository.CumulativeRunRepository;
import com.kkokkkok.backend.repository.EditRunRepository;
import com.kkokkkok.backend.repository.ImageAssetRepository;
import com.kkokkkok.backend.repository.InspectionRepository;
import com.kkokkkok.backend.repository.PlaceAssetLinkRepository;
import com.kkokkkok.backend.repository.SensitivePlaceRepository;
import com.kkokkkok.backend.client.AnalysisClient;
import com.kkokkkok.backend.client.CumulativeScoreClient;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A reproducible first-pass score over saved single-photo inspections. */
@Service
public class CumulativeAnalysisService {
    public static final String VERSION = "cumulative-score-v1-provisional";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(CumulativeAnalysisService.class);

    private final SensitivePlaceRepository places;
    private final PlaceAssetLinkRepository links;
    private final ImageAssetRepository assets;
    private final InspectionRepository inspections;
    private final CumulativeRunRepository runs;
    private final ImageAssetService assetService;
    private final AnalysisClient analysisClient;
    private final PilotOwnership ownership;
    private final CumulativeScoreClient scoreClient;
    private final EditRunRepository edits;

    public CumulativeAnalysisService(SensitivePlaceRepository places, PlaceAssetLinkRepository links,
                                     ImageAssetRepository assets, InspectionRepository inspections,
                                     CumulativeRunRepository runs, ImageAssetService assetService,
                                     AnalysisClient analysisClient, PilotOwnership ownership,
                                     CumulativeScoreClient scoreClient, EditRunRepository edits) {
        this.scoreClient = scoreClient;
        this.edits = edits;
        this.places = places;
        this.links = links;
        this.assets = assets;
        this.inspections = inspections;
        this.runs = runs;
        this.assetService = assetService;
        this.analysisClient = analysisClient;
        this.ownership = ownership;
    }

    public List<Map<String, Object>> listPlaces(UUID installationId) {
        return places.findAllByInstallationIdOrderByCreatedAtAsc(installationId).stream()
                .map(this::placeView).toList();
    }

    @Transactional
    public Map<String, Object> createPlace(UUID installationId, String name, String category,
                                           double latitude, double longitude, Integer radiusMeters) {
        return createPlace(installationId, name, category, latitude, longitude, radiusMeters, null);
    }

    @Transactional
    public Map<String, Object> createPlace(UUID installationId, String name, String category,
                                           double latitude, double longitude, Integer radiusMeters, String address) {
        validateCoordinates(latitude, longitude);
        if (!List.of("home", "work", "school", "other").contains(category))
            throw new ApiFailure(400, "INVALID_PLACE_CATEGORY", "장소 종류를 확인해 주세요.");
        validateRadius(radiusMeters);
        SensitivePlace place = places.save(new SensitivePlace(UUID.randomUUID(), installationId,
                name.trim(), category, latitude, longitude, radiusMeters, address(address)));
        return placeView(place);
    }

    public Map<String, Object> getPlace(UUID installationId, UUID placeId) {
        return placeView(requirePlace(installationId, placeId));
    }

    @Transactional
    public Map<String, Object> updatePlace(UUID installationId, UUID placeId, String name, String category,
                                          double latitude, double longitude, Integer radiusMeters) {
        return updatePlace(installationId, placeId, name, category, latitude, longitude, radiusMeters, null);
    }

    @Transactional
    public Map<String, Object> updatePlace(UUID installationId, UUID placeId, String name, String category,
                                          double latitude, double longitude, Integer radiusMeters, String address) {
        validateCoordinates(latitude, longitude);
        if (!List.of("home", "work", "school", "other").contains(category))
            throw new ApiFailure(400, "INVALID_PLACE_CATEGORY", "장소 종류를 확인해 주세요.");
        validateRadius(radiusMeters);
        SensitivePlace place = requirePlace(installationId, placeId);
        place.update(name.trim(), category, latitude, longitude, radiusMeters, address(address));
        return placeView(place);
    }

    @Transactional
    public void deletePlace(UUID installationId, UUID placeId) {
        requirePlace(installationId, placeId);
        links.deleteAllByPlaceId(placeId);
        runs.deleteAll(runs.findAllByPlaceIdOrderByCreatedAtDesc(placeId));
        places.deleteById(placeId);
    }

    @Transactional
    public Map<String, Object> linkAsset(UUID installationId, UUID placeId, UUID assetId) {
        requirePlace(installationId, placeId);
        assetService.get(assetId);
        ImageAsset asset = assets.findById(assetId)
                .orElseThrow(() -> new ApiFailure(404, "ASSET_NOT_FOUND", "사진을 찾을 수 없습니다."));
        links.findByPlaceIdAndAssetId(placeId, assetId).orElseGet(() -> links.save(new PlaceAssetLink(placeId, assetId)));
        return assetView(asset);
    }

    @Transactional
    public void unlinkAsset(UUID installationId, UUID placeId, UUID assetId) {
        requirePlace(installationId, placeId);
        assetService.get(assetId);
        links.deleteByPlaceIdAndAssetId(placeId, assetId);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listPlaceAssets(UUID installationId, UUID placeId) {
        requirePlace(installationId, placeId);
        return links.findAllByPlaceIdOrderByCreatedAtDesc(placeId).stream()
                .map(link -> { assetService.get(link.getAssetId()); return assets.findById(link.getAssetId()).map(this::assetView).orElse(null); })
                .filter(java.util.Objects::nonNull).toList();
    }

    public Map<String, Object> run(UUID installationId, UUID placeId, List<UUID> assetIds) {
        SensitivePlace place = requirePlace(installationId, placeId);
        if (assetIds.isEmpty() || assetIds.size() > 100 || assetIds.stream().distinct().count() != assetIds.size())
            throw new ApiFailure(400, "INVALID_CUMULATIVE_REQUEST", "1~100장의 서로 다른 사진을 선택해 주세요.");

        assetIds.forEach(assetService::get);
        List<PhotoEvidence> photos = new ArrayList<>();
        List<Map<String, Object>> excluded = new ArrayList<>();
        for (UUID assetId : assetIds) {
            if (links.findByPlaceIdAndAssetId(placeId, assetId).isEmpty())
                throw new ApiFailure(400, "ASSET_NOT_LINKED_TO_PLACE", "선택한 사진이 이 장소에 연결되어 있지 않습니다.");
            ImageAsset asset = assets.findById(assetId)
                    .orElseThrow(() -> new ApiFailure(404, "ASSET_NOT_FOUND", "사진을 찾을 수 없습니다."));
            if (asset.isMock() || !"original".equals(asset.getAssetRole())) {
                excluded.add(exclusion(assetId, "실제 원본 사진이 아니어서 누적 분석에서 제외했어요."));
                continue;
            }
            if (asset.getCaptureLatitude() == null || asset.getCaptureLongitude() == null) {
                excluded.add(exclusion(assetId, "촬영 위치가 없어 누적 분석에서 제외했어요."));
                continue;
            }
            Inspection inspection = inspections.findAllByAssetIdOrderByCreatedAtDesc(assetId).stream()
                    .filter(item -> item.getInspectionId() != null && "completed".equals(item.getStatus()))
                    .findFirst().orElse(null);
            if (inspection == null) {
                excluded.add(exclusion(assetId, "완료된 사진 검사가 없어 제외했어요."));
                continue;
            }
            Map<String, Object> analysis;
            try { analysis = analysisClient.get(inspection.getInspectionId()); }
            catch (RuntimeException failure) {
                excluded.add(exclusion(assetId, "사진 검사 결과를 불러오지 못해 제외했어요."));
                continue;
            }
            if (analysis == null || !"completed".equals(analysis.get("status"))) {
                excluded.add(exclusion(assetId, "최근 사진 검사가 완료 상태가 아니어서 제외했어요."));
                continue;
            }
            if (Boolean.TRUE.equals(analysis.get("mock"))) {
                excluded.add(exclusion(assetId, "모의 검사 결과라 누적 점수에 반영하지 않았어요."));
                continue;
            }
            photos.add(new PhotoEvidence(asset, inspection, analysis, sha256(assetId),
                    asset.getCaptureLatitude(), asset.getCaptureLongitude()));
        }

        Map<String, Object> snapshot = new LinkedHashMap<>();
        UUID runId = UUID.randomUUID();
        snapshot.put("runId", runId);
        snapshot.put("placeId", placeId);
        // The cumulative score service when it is configured and answers; otherwise the provisional
        // calculation below. `algorithmVersion` in the result says which one produced it.
        Map<String, Object> scored = photos.isEmpty() || !scoreClient.configured() ? null : remoteScore(place, photos, excluded);
        snapshot.putAll(scored != null ? scored : localScore(place, photos));
        snapshot.put("excluded", excluded);
        snapshot.put("createdAt", Instant.now().toString());

        runs.save(new CumulativeRun(runId, placeId, String.valueOf(snapshot.get("algorithmVersion")), JSON.writeValueAsString(snapshot)));
        return withMap(snapshot, place);
    }

    private Map<String, Object> localScore(SensitivePlace place, List<PhotoEvidence> photos) {
        List<GroupEvidence> groups = group(photos, place);
        CumulativeScoreCalculator.Score calculation = CumulativeScoreCalculator.calculate(groups.stream()
                .map(group -> new CumulativeScoreCalculator.GroupScore(group.specificity(), group.visitDays(),
                        group.placeDistanceWeight())).toList());
        Integer score = calculation.score();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("algorithmVersion", VERSION);
        fields.put("score", score);
        fields.put("scoreMeaning", "relative_score_not_probability");
        fields.put("mock", false);
        fields.put("scoreStatus", score == null ? "not_assessed" : "calculated");
        fields.put("scoreNotice", score == null
                ? "단독 검사에서 평가된 위치 단서가 없어 점수를 계산하지 않았어요."
                : "초기 규칙 기반 상대 점수예요. 확률이나 주소 식별 결과가 아니며 규칙을 개선할 수 있어요.");
        fields.put("riskLevel", score == null ? "not_assessed" : score >= 70 ? "high" : score >= 40 ? "caution" : "low");
        fields.put("repeatComponent", round(calculation.repeatComponent()));
        fields.put("combinationComponent", round(calculation.combinationComponent()));
        List<Map<String, Object>> views = groups.stream().map(GroupEvidence::toMap).toList();
        fields.put("groups", views);
        // The photos to protect first: an edited photo keeps only the cues an edit cannot cover, and
        // leaves its group when none is left. Groups and their distance to the place stay as they are.
        CumulativePriority.Result priority = score == null ? null : CumulativePriority.choose(
                groups.stream().map(GroupEvidence::editablePhotos).toList(),
                edited -> exact(CumulativeScoreCalculator.calculate(groups.stream().map(group -> group.scoreWith(edited)).toList())));
        fields.put("protectionPriority", CumulativePriority.view(score, priority, views));
        return fields;
    }

    /** The score before rounding; 0 when no cue is left to assess. */
    private static double exact(CumulativeScoreCalculator.Score score) {
        return score.score() == null ? 0 : 100.0 * (1.0 - (1.0 - score.repeatComponent()) * (1.0 - score.combinationComponent()));
    }

    /**
     * Adds where each group is ({@code groups[].map}) to a run as it goes back. Login mode only, as a
     * place's own coordinates: an unverified installation header must never be enough to read where
     * someone lives. Positions are read now from the photos and never stored with the run, so a
     * photo deleted since is simply not shown.
     */
    private Map<String, Object> withMap(Map<String, Object> run, SensitivePlace place) {
        if (!ownership.loginMode() || !(run.get("groups") instanceof List<?> groups)) return run;
        List<Object> located = new ArrayList<>();
        for (Object item : groups) {
            if (!(item instanceof Map<?, ?> raw)) { located.add(item); continue; }
            @SuppressWarnings("unchecked") Map<String, Object> group = new LinkedHashMap<>((Map<String, Object>) raw);
            List<Map<String, Object>> photos = new ArrayList<>();
            Map<String, Object> centre = null;
            String centreId = group.get("centerAssetId") == null ? null : String.valueOf(group.get("centerAssetId"));
            if (group.get("assetIds") instanceof List<?> assetIds) for (Object id : assetIds) {
                ImageAsset asset;
                try { asset = assets.findById(UUID.fromString(String.valueOf(id))).orElse(null); }
                catch (IllegalArgumentException invalid) { continue; }
                if (asset == null || asset.getCaptureLatitude() == null || asset.getCaptureLongitude() == null) continue;
                Map<String, Object> photo = new LinkedHashMap<>();
                photo.put("assetId", asset.getId());
                photo.put("latitude", asset.getCaptureLatitude());
                photo.put("longitude", asset.getCaptureLongitude());
                photos.add(photo);
                if (asset.getId().toString().equals(centreId))
                    centre = Map.of("latitude", asset.getCaptureLatitude(), "longitude", asset.getCaptureLongitude());
            }
            if (!photos.isEmpty()) {
                // The group's centre as its score took it: the centre photo when the run names one, else the mean.
                if (centre == null) centre = Map.of(
                        "latitude", photos.stream().mapToDouble(photo -> (Double) photo.get("latitude")).average().orElseThrow(),
                        "longitude", photos.stream().mapToDouble(photo -> (Double) photo.get("longitude")).average().orElseThrow());
                Map<String, Object> map = new LinkedHashMap<>();
                map.put("center", centre);
                map.put("distanceMeters", (int) Math.round(CumulativeSpatialGrouper.distance(
                        (Double) centre.get("latitude"), (Double) centre.get("longitude"), place.getLatitude(), place.getLongitude())));
                map.put("photos", photos);
                group.put("map", map);
            }
            located.add(group);
        }
        Map<String, Object> out = new LinkedHashMap<>(run);
        out.put("groups", located);
        return out;
    }

    /**
     * Null when the service did not answer usably: the caller then calculates locally. Adds to `excluded`.
     *
     * <p>A photo goes with the cues its newest protection edit covered ({@code edited}), when that edit
     * was made from the inspection that is sent and is not a mock. The service's person-level check
     * reads what those edits leave ({@code personCheck} of the run); the score does not use them.
     */
    private Map<String, Object> remoteScore(SensitivePlace place, List<PhotoEvidence> photos, List<Map<String, Object>> excluded) {
        List<CumulativeScoreClient.Photo> request = new ArrayList<>();
        List<CumulativeRemoteMapper.Member> members = new ArrayList<>();
        for (PhotoEvidence photo : photos) {
            UUID inspectionId = photo.inspection().getInspectionId();
            CumulativeRemoteMapper.Covered covered = edits
                    .findFirstBySourceAssetIdAndInspectionIdAndStatusAndMockFalseOrderByCreatedAtDesc(photo.asset().getId(), inspectionId, "completed")
                    .map(edit -> new CumulativeRemoteMapper.Covered(edit.getEditId(), edit.getCueIds().stream().sorted().toList())).orElse(null);
            request.add(new CumulativeScoreClient.Photo(inspectionId.toString(), request.size() + 1,
                    photo.latitude(), photo.longitude(), photo.visitDate().toString(), covered == null ? List.of() : covered.cueIds()));
            members.add(new CumulativeRemoteMapper.Member(photo.asset().getId(), inspectionId, photo.contentHash(), cueTitles(photo), covered, cueLabels(photo)));
        }
        try {
            Map<String, Object> answer = scoreClient.score(place.getLatitude(), place.getLongitude(), request);
            Map<String, Object> fields = CumulativeRemoteMapper.fields(answer, members);
            excluded.addAll(CumulativeRemoteMapper.exclusions(answer, members));
            return fields;
        } catch (CumulativeScoreClient.Unavailable failure) {
            // Never the request: it holds coordinates.
            LOG.warn("Cumulative score service unavailable ({}); using the provisional calculation", failure.getMessage());
            return null;
        }
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getRun(UUID installationId, UUID runId) {
        CumulativeRun run = runs.findById(runId)
                .orElseThrow(() -> new ApiFailure(404, "CUMULATIVE_RUN_NOT_FOUND", "누적 분석 결과를 찾을 수 없습니다."));
        return withMap(decode(run.getResultJson()), requirePlace(installationId, run.getPlaceId()));
    }

    /** Deletes only this result snapshot; the place and its photos stay. */
    @Transactional
    public void deleteRun(UUID installationId, UUID runId) {
        CumulativeRun run = runs.findById(runId)
                .orElseThrow(() -> new ApiFailure(404, "CUMULATIVE_RUN_NOT_FOUND", "누적 분석 결과를 찾을 수 없습니다."));
        requirePlace(installationId, run.getPlaceId());
        runs.delete(run);
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> listRuns(UUID installationId, UUID placeId) {
        SensitivePlace place = requirePlace(installationId, placeId);
        return runs.findAllByPlaceIdOrderByCreatedAtDesc(placeId).stream()
                .map(item -> withMap(decode(item.getResultJson()), place)).toList();
    }

    private List<GroupEvidence> group(List<PhotoEvidence> input, SensitivePlace place) {
        List<GroupEvidence> groups = new ArrayList<>();
        Map<UUID, PhotoEvidence> byId = input.stream().collect(java.util.stream.Collectors.toMap(
                photo -> photo.asset().getId(), photo -> photo));
        List<CumulativeSpatialGrouper.Point> points = input.stream().map(photo ->
                new CumulativeSpatialGrouper.Point(photo.asset().getId(), photo.latitude(), photo.longitude())).toList();
        for (CumulativeSpatialGrouper.Group group : CumulativeSpatialGrouper.group(points)) {
            PhotoEvidence center = byId.get(group.centerId());
            List<PhotoEvidence> members = group.memberIds().stream().map(byId::get).toList();
            groups.add(buildGroup(center, members, place));
        }
        return groups;
    }

    private GroupEvidence buildGroup(PhotoEvidence center, List<PhotoEvidence> members, SensitivePlace place) {
        List<CueEvidence> cues = new ArrayList<>();
        for (PhotoEvidence photo : members) {
            Object raw = photo.analysis().get("riskFactors");
            if (!(raw instanceof List<?> factors)) continue;
            for (Object item : factors) {
                if (!(item instanceof Map<?, ?> rawCue)) continue;
                @SuppressWarnings("unchecked") Map<String, Object> cue = (Map<String, Object>) rawCue;
                double specificity = specificity(cue);
                if (specificity <= 0) continue;
                cues.add(new CueEvidence(photo, String.valueOf(cue.getOrDefault("id", "")),
                        readableCue(cue), cardLabel(cue), specificity, editable(cue)));
            }
        }
        double specificity = cues.stream().mapToDouble(CueEvidence::specificity).max().orElse(0);
        CueEvidence strongest = cues.stream().max(Comparator.comparingDouble(CueEvidence::specificity)
                .thenComparing(CueEvidence::title, Comparator.reverseOrder())).orElse(null);
        List<PhotoEvidence> uniquePhotos = members.stream().collect(java.util.stream.Collectors.toMap(
                PhotoEvidence::contentHash, photo -> photo, (first, ignored) -> first, LinkedHashMap::new)).values().stream().toList();
        long visitDays = uniquePhotos.stream().map(PhotoEvidence::visitDate).distinct().count();
        double distanceToPlace = CumulativeSpatialGrouper.distance(center.latitude(), center.longitude(), place.getLatitude(), place.getLongitude());
        double weight = distanceWeight(distanceToPlace);
        double repeatContribution = CumulativeScoreCalculator.repeatContribution(specificity, (int) visitDays, weight);
        String groupName = strongest == null ? "장소 묶음 · " + members.size() + "장"
                : strongest.title() + " · " + members.size() + "장";
        return new GroupEvidence(UUID.randomUUID(), groupName, members, uniquePhotos, cues, specificity,
                (int) visitDays, distanceBand(distanceToPlace), weight, repeatContribution, center.asset().getId());
    }

    private double specificity(Map<String, Object> cue) {
        Object human = cue.get("humanRisk");
        Object model = cue.get("modelRisk");
        String risk = human != null && !"null".equalsIgnoreCase(String.valueOf(human))
                ? String.valueOf(human) : String.valueOf(model);
        return switch (risk.toLowerCase()) {
            case "high", "높음", "지점 하나", "specific" -> 1.0;
            case "caution", "medium", "주의", "몇 곳", "neighborhood" -> 0.6;
            case "low", "낮음", "city", "district" -> 0.2;
            default -> 0.0;
        };
    }

    /** {@code riskFactors[].id -> title} of the photo's inspection: how the single-photo result names each cue. */
    private Map<String, String> cueTitles(PhotoEvidence photo) {
        Map<String, String> titles = new LinkedHashMap<>();
        if (photo.analysis().get("riskFactors") instanceof List<?> factors) for (Object item : factors) {
            if (!(item instanceof Map<?, ?> rawCue) || rawCue.get("id") == null) continue;
            @SuppressWarnings("unchecked") Map<String, Object> cue = (Map<String, Object>) rawCue;
            titles.put(String.valueOf(cue.get("id")), readableCue(cue));
        }
        return titles;
    }

    /** {@code riskFactors[].id -> display.title}: the card wording of the cues the inspection worded. */
    private Map<String, String> cueLabels(PhotoEvidence photo) {
        Map<String, String> labels = new LinkedHashMap<>();
        if (photo.analysis().get("riskFactors") instanceof List<?> factors) for (Object item : factors) {
            if (!(item instanceof Map<?, ?> rawCue) || rawCue.get("id") == null) continue;
            @SuppressWarnings("unchecked") Map<String, Object> cue = (Map<String, Object>) rawCue;
            String label = cardLabel(cue);
            if (label != null) labels.put(String.valueOf(cue.get("id")), label);
        }
        return labels;
    }

    /** What the cue is in its photo, as the single-photo result words it ({@code display.title}); null without one. */
    private static String cardLabel(Map<String, Object> cue) {
        return cue.get("display") instanceof Map<?, ?> display && display.get("title") instanceof String text && !text.isBlank()
                ? text.trim() : null;
    }

    /** A cue an edit can cover: it has a place in the photo, or it is the photo's metadata (removed on re-encoding). */
    private boolean editable(Map<String, Object> cue) {
        return cue.get("bbox") != null || (cue.get("regions") instanceof List<?> regions && !regions.isEmpty())
                || "metadata".equals(cue.get("type"));
    }

    private String readableCue(Map<String, Object> cue) {
        for (String key : List.of("title", "name", "text", "type")) {
            Object value = cue.get(key);
            if (value instanceof String text && !text.isBlank() && !"null".equalsIgnoreCase(text)) return text;
        }
        return "평가된 위치 단서";
    }

    private double distanceWeight(double meters) {
        if (meters <= 500) return 1.0;
        if (meters <= 1_000) return 0.8;
        if (meters <= 3_000) return 0.5;
        return 0.0;
    }

    private String distanceBand(double meters) {
        if (meters <= 500) return "within_500m";
        if (meters <= 1_000) return "within_1km";
        if (meters <= 3_000) return "within_3km";
        return "over_3km";
    }

    private String sha256(UUID assetId) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(assetService.loadForAnalysis(assetId).bytes())); }
        catch (Exception failure) { return assetId.toString(); }
    }

    private SensitivePlace requirePlace(UUID installationId, UUID placeId) {
        return places.findByIdAndInstallationId(placeId, installationId)
                .orElseThrow(() -> new ApiFailure(404, "PLACE_NOT_FOUND", "등록한 장소를 찾을 수 없습니다."));
    }

    private Map<String, Object> placeView(SensitivePlace place) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("placeId", place.getId());
        view.put("name", place.getName());
        view.put("category", place.getCategory());
        view.put("radiusMeters", place.getRadiusMeters());
        view.put("createdAt", place.getCreatedAt());
        // Coordinates and address go back only to an authenticated owner (login mode); an unverified installation
        // header must never be enough to read where someone lives.
        if (ownership.loginMode()) {
            view.put("latitude", place.getLatitude());
            view.put("longitude", place.getLongitude());
            view.put("address", place.getAddress());
        }
        return view;
    }

    private static String address(String value) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.strip();
        return trimmed.length() > 200 ? trimmed.substring(0, 200) : trimmed;
    }

    private Map<String, Object> assetView(ImageAsset asset) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("assetId", asset.getId());
        view.put("contentType", asset.getContentType());
        view.put("sizeBytes", asset.getSizeBytes());
        view.put("locationStatus", asset.getCaptureLocationSource());
        view.put("capturedAt", asset.getCapturedAt());
        view.put("labels", asset.getLabels());
        view.put("assetRole", asset.getAssetRole());
        view.put("mock", asset.isMock());
        view.put("createdAt", asset.getCreatedAt());
        return view;
    }

    private Map<String, Object> exclusion(UUID assetId, String reason) {
        return Map.of("assetId", assetId, "reason", reason);
    }

    private void validateCoordinates(double latitude, double longitude) {
        if (!Double.isFinite(latitude) || latitude < -90 || latitude > 90
                || !Double.isFinite(longitude) || longitude < -180 || longitude > 180)
            throw new ApiFailure(400, "INVALID_PLACE_LOCATION", "장소 위치를 확인해 주세요.");
    }

    private void validateRadius(Integer radiusMeters) {
        if (radiusMeters == null || !List.of(100, 300, 500, 1_000).contains(radiusMeters))
            throw new ApiFailure(400, "INVALID_PLACE_RADIUS", "보호 반경은 100m, 300m, 500m, 1km 중에서 선택해 주세요.");
    }

    private double round(double value) { return Math.round(value * 10_000.0) / 10_000.0; }

    private Map<String, Object> decode(String json) {
        return JSON.readValue(json, new TypeReference<>() {});
    }

    private record PhotoEvidence(ImageAsset asset, Inspection inspection, Map<String, Object> analysis,
                                 String contentHash, double latitude, double longitude) {
        private LocalDate visitDate() {
            return asset.getCapturedAt() == null ? asset.getCreatedAt().atZone(ZoneOffset.UTC).toLocalDate()
                    : asset.getCapturedAt().toLocalDate();
        }
    }

    private record CueEvidence(PhotoEvidence photo, String id, String title, String label, double specificity, boolean editable) {}

    private record GroupEvidence(UUID groupId, String name, List<PhotoEvidence> photos,
                                 List<PhotoEvidence> uniquePhotos, List<CueEvidence> cues,
                                 double specificity, int visitDays, String distanceBand,
                                 double placeDistanceWeight, double repeatContribution, UUID centerAssetId) {
        /** The photos an edit can change: those with a cue it can cover. */
        private List<UUID> editablePhotos() {
            return photos.stream().map(photo -> photo.asset().getId())
                    .filter(id -> cues.stream().anyMatch(cue -> cue.editable() && cue.photo().asset().getId().equals(id))).toList();
        }

        /** The group's score input once the given photos are edited (see localScore). */
        private CumulativeScoreCalculator.GroupScore scoreWith(java.util.Set<UUID> edited) {
            List<CueEvidence> left = cues.stream()
                    .filter(cue -> !cue.editable() || !edited.contains(cue.photo().asset().getId())).toList();
            List<PhotoEvidence> staying = photos.stream().filter(photo -> !edited.contains(photo.asset().getId())
                    || left.stream().anyMatch(cue -> cue.photo() == photo)).toList();
            long days = staying.stream().collect(java.util.stream.Collectors.toMap(
                    PhotoEvidence::contentHash, photo -> photo, (first, ignored) -> first, LinkedHashMap::new)).values().stream()
                    .map(PhotoEvidence::visitDate).distinct().count();
            return new CumulativeScoreCalculator.GroupScore(
                    left.stream().mapToDouble(CueEvidence::specificity).max().orElse(0), (int) days, placeDistanceWeight);
        }

        private Map<String, Object> toMap() {
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("groupId", groupId);
            result.put("name", name);
            result.put("assetIds", photos.stream().map(photo -> photo.asset().getId()).toList());
            result.put("inspectionIds", photos.stream().map(photo -> photo.inspection().getInspectionId()).distinct().toList());
            result.put("photoCount", photos.size());
            result.put("independentPhotoCount", uniquePhotos.size());
            result.put("visitDays", visitDays);
            result.put("locationGroupRadiusMeters", (int) CumulativeSpatialGrouper.RADIUS_METERS);
            result.put("placeDistanceBand", distanceBand);
            result.put("specificity", specificity);
            result.put("riskLevel", CumulativePriority.riskLevel(specificity));
            result.put("centerAssetId", centerAssetId);
            result.put("repeatContribution", Math.round(repeatContribution * 10_000.0) / 10_000.0);
            result.put("evidence", cues.stream().map(cue -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("assetId", cue.photo().asset().getId());
                item.put("inspectionId", cue.photo().inspection().getInspectionId());
                item.put("cueId", cue.id());
                item.put("title", cue.title());
                // What the cue is in this photo; the title is the kind of cue, shared between photos.
                if (cue.label() != null) item.put("display", Map.of("title", cue.label()));
                item.put("specificity", cue.specificity());
                return item;
            }).toList());
            return result;
        }
    }
}
