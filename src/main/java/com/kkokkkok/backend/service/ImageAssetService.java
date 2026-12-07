package com.kkokkkok.backend.service;

import com.kkokkkok.backend.apiPayload.exception.ApiFailure;
import com.kkokkkok.backend.domain.ImageAsset;
import com.kkokkkok.backend.repository.ImageAssetRepository;
import com.kkokkkok.backend.web.dto.AssetResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class ImageAssetService {
    private static final long MAX_BYTES = 10L * 1024 * 1024;
    private final ImageAssetRepository repository;
    private final AssetStorage storage;
    private final ImageMetadataExtractor metadataExtractor;
    private final PilotOwnership ownership;

    public ImageAssetService(ImageAssetRepository repository, AssetStorage storage,
                             ImageMetadataExtractor metadataExtractor, PilotOwnership ownership) {
        this.repository = repository;
        this.storage = storage;
        this.metadataExtractor = metadataExtractor;
        this.ownership = ownership;
    }

    @Transactional
    public AssetResponse upload(MultipartFile file, List<String> labels) {
        if (file == null || file.isEmpty()) throw new ApiFailure(400, "INVALID_PHOTO", "사진을 선택해 주세요.");
        if (file.getSize() > MAX_BYTES) throw new ApiFailure(413, "PHOTO_TOO_LARGE", "사진은 10MB 이하여야 합니다.");
        byte[] bytes;
        try { bytes = file.getBytes(); }
        catch (Exception e) { throw new ApiFailure(400, "INVALID_PHOTO", "사진을 읽을 수 없습니다."); }
        String contentType = imageType(bytes);
        List<String> safeLabels = normalizeLabels(labels);
        var metadata = metadataExtractor.extract(bytes);
        UUID id = UUID.randomUUID();
        String key = storage.save(id, bytes, contentType);
        try {
            ImageAsset asset = new ImageAsset(id, contentType, bytes.length, key,
                    metadata.latitude(), metadata.longitude(), metadata.capturedAt(), metadata.locationStatus(),
                    safeLabels, "original", null, false);
            asset.assignOwner(ownership.current());
            return AssetResponse.from(repository.save(asset));
        } catch (RuntimeException e) {
            storage.delete(key);
            throw e;
        }
    }

    @Transactional(readOnly = true)
    public List<AssetResponse> list() {
        UUID owner = ownership.current();
        return (owner == null ? repository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"))
                : repository.findAllByOwnerInstallationIdOrderByCreatedAtDesc(owner)).stream().map(AssetResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public AssetResponse get(UUID id) { return AssetResponse.from(find(id)); }

    @Transactional(readOnly = true)
    public StoredAsset readContent(UUID id) {
        ImageAsset asset = find(id);
        return storedAsset(asset);
    }

    @Transactional(readOnly = true)
    public StoredAsset loadForAnalysis(UUID id) { return storedAsset(find(id)); }

    @Transactional
    public AssetResponse replaceLabels(UUID id, List<String> labels) {
        ImageAsset asset = find(id);
        asset.replaceLabels(normalizeLabels(labels));
        return AssetResponse.from(asset);
    }

    @Transactional
    public AssetResponse setManualCaptureLocation(UUID id, double latitude, double longitude) {
        if (!Double.isFinite(latitude) || latitude < -90 || latitude > 90
                || !Double.isFinite(longitude) || longitude < -180 || longitude > 180)
            throw new ApiFailure(400, "INVALID_CAPTURE_LOCATION", "촬영 위치 좌표를 확인해 주세요.");
        ImageAsset asset = find(id);
        asset.setManualCaptureLocation(latitude, longitude);
        return AssetResponse.from(asset);
    }

    /** Earliest accepted manual capture date; anything older is treated as a typo. */
    private static final java.time.LocalDate MIN_CAPTURED_DATE = java.time.LocalDate.of(1900, 1, 1);

    @Transactional
    public AssetResponse setManualCapturedDate(UUID id, java.time.LocalDate date) {
        // Clients are in Korea; a day of slack keeps "today" valid across time zones.
        java.time.LocalDate latest = java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(1);
        if (date == null || date.isBefore(MIN_CAPTURED_DATE) || date.isAfter(latest))
            throw new ApiFailure(400, "INVALID_CAPTURED_DATE", "촬영 날짜를 확인해 주세요.");
        ImageAsset asset = find(id);
        asset.setManualCapturedDate(date);
        return AssetResponse.from(asset);
    }

    @Transactional
    public AssetResponse storeEditedVersion(UUID sourceAssetId, byte[] bytes, String contentType, boolean mock) {
        if (bytes == null || bytes.length == 0) throw new ApiFailure(502, "EDIT_OUTPUT_EMPTY", "수정 결과 이미지가 비어 있습니다.");
        if (bytes.length > MAX_BYTES) throw new ApiFailure(413, "EDIT_OUTPUT_TOO_LARGE", "수정 결과 이미지는 10MB 이하여야 합니다.");
        ImageAsset source = find(sourceAssetId);
        if (!imageType(bytes).equals(contentType)) throw new ApiFailure(502, "INVALID_EDIT_OUTPUT", "수정 결과 이미지 형식이 올바르지 않습니다.");
        var metadata = metadataExtractor.extract(bytes);
        UUID id = UUID.randomUUID();
        String key = storage.save(id, bytes, contentType);
        try {
            ImageAsset asset = new ImageAsset(id, contentType, bytes.length, key,
                    metadata.latitude(), metadata.longitude(), metadata.capturedAt(), metadata.locationStatus(),
                    source.getLabels(), "edited", sourceAssetId, mock);
            asset.assignOwner(source.getOwnerInstallationId());
            return AssetResponse.from(repository.save(asset));
        } catch (RuntimeException e) {
            storage.delete(key);
            throw e;
        }
    }

    @Transactional
    public void delete(UUID id) {
        ImageAsset asset = find(id);
        storage.delete(asset.getStorageKey());
        repository.delete(asset);
    }

    private ImageAsset find(UUID id) {
        var asset = repository.findById(id).orElseThrow(() -> new ApiFailure(404, "ASSET_NOT_FOUND", "사진을 찾을 수 없습니다."));
        ownership.require(asset.getOwnerInstallationId());
        return asset;
    }

    private StoredAsset storedAsset(ImageAsset asset) {
        return new StoredAsset(asset.getId(), asset.getContentType(), storage.read(asset.getStorageKey()),
                asset.getCaptureLatitude(), asset.getCaptureLongitude(), asset.getCapturedAt());
    }

    private List<String> normalizeLabels(List<String> labels) {
        if (labels == null) return List.of();
        if (labels.size() > 10) throw new ApiFailure(400, "INVALID_LABELS", "사진 라벨은 10개까지 지정할 수 있습니다.");
        var normalized = labels.stream().map(value -> value == null ? "" : value.trim()).toList();
        if (normalized.stream().anyMatch(value -> value.isBlank() || value.length() > 40))
            throw new ApiFailure(400, "INVALID_LABELS", "라벨은 비어 있을 수 없고 40자 이하여야 합니다.");
        if (normalized.stream().distinct().count() != normalized.size())
            throw new ApiFailure(400, "INVALID_LABELS", "같은 라벨을 중복 지정할 수 없습니다.");
        return normalized;
    }

    private String imageType(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 216 && (bytes[2] & 255) == 255) return "image/jpeg";
        if (bytes.length >= 8 && Arrays.equals(Arrays.copyOf(bytes, 8), new byte[]{(byte)137,80,78,71,13,10,26,10})) return "image/png";
        if (bytes.length >= 12 && new String(bytes, 0, 4, StandardCharsets.US_ASCII).equals("RIFF")
                && new String(bytes, 8, 4, StandardCharsets.US_ASCII).equals("WEBP")) return "image/webp";
        throw new ApiFailure(415, "UNSUPPORTED_PHOTO", "JPEG, PNG, WebP 사진만 지원합니다.");
    }

    public record StoredAsset(UUID assetId, String contentType, byte[] bytes, Double latitude,
                              Double longitude, java.time.LocalDateTime capturedAt) {}
}
