package com.kkokkkok.backend.service;

import com.kkokkkok.backend.domain.ImageAsset;
import com.kkokkkok.backend.domain.Inspection;
import com.kkokkkok.backend.domain.PlaceAssetLink;
import com.kkokkkok.backend.domain.SensitivePlace;
import com.kkokkkok.backend.repository.ImageAssetRepository;
import com.kkokkkok.backend.repository.InspectionRepository;
import com.kkokkkok.backend.repository.PlaceAssetLinkRepository;
import com.kkokkkok.backend.repository.SensitivePlaceRepository;
import com.kkokkkok.backend.repository.UserAccountRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Prepared test data for local development: photos that were already inspected, so the cumulative
 * analysis can be tried without inspecting them again. Off unless {@code seed.dir} names a folder
 * holding {@code manifest.json} and the photos it lists (docs/local-seed.md gives the format).
 *
 * <p>A photo is loaded once per database: its analysis-server inspection id is unique, so the first
 * account that signs in owns the prepared photos. The prepared place is added for the account that
 * owns them. With login off, the photos are loaded at start without an owner and no place is added
 * (a place belongs to an app installation, which is not known here).
 *
 * <p>The analysis records themselves are not loaded here: they are files of the analysis server and
 * are copied into its data folder (see the same document). Nothing here is logged but counts.
 */
@Service
public class LocalSeedService implements ApplicationRunner {
    private static final Logger LOG = LoggerFactory.getLogger(LocalSeedService.class);
    private final Path directory;
    private final boolean authEnabled;
    private final boolean pilotEnabled;
    private final ImageAssetRepository assets;
    private final InspectionRepository inspections;
    private final SensitivePlaceRepository places;
    private final PlaceAssetLinkRepository links;
    private final UserAccountRepository users;
    private final AssetStorage storage;
    private final TransactionTemplate transaction;

    public LocalSeedService(@Value("${seed.dir:}") String directory,
                            @Value("${app.auth.enabled:false}") boolean authEnabled,
                            @Value("${app.pilot.enabled:false}") boolean pilotEnabled,
                            ImageAssetRepository assets, InspectionRepository inspections,
                            SensitivePlaceRepository places, PlaceAssetLinkRepository links, UserAccountRepository users,
                            AssetStorage storage, PlatformTransactionManager manager) {
        this.directory = directory == null || directory.isBlank() ? null : Path.of(directory.trim()).toAbsolutePath().normalize();
        this.authEnabled = authEnabled;
        this.pilotEnabled = pilotEnabled;
        this.assets = assets;
        this.inspections = inspections;
        this.places = places;
        this.links = links;
        this.users = users;
        this.storage = storage;
        this.transaction = new TransactionTemplate(manager);
    }

    public boolean configured() { return !bundles().isEmpty(); }

    /** The seed folder itself when it holds a manifest, and each folder directly under it that does. */
    private List<Path> bundles() {
        if (directory == null || !Files.isDirectory(directory)) return List.of();
        List<Path> found = new ArrayList<>();
        if (Files.isRegularFile(directory.resolve("manifest.json"))) found.add(directory);
        try (var children = Files.list(directory)) {
            children.filter(child -> Files.isDirectory(child) && Files.isRegularFile(child.resolve("manifest.json"))).sorted().forEach(found::add);
        } catch (java.io.IOException failure) { return found; }
        return found;
    }

    /** Accounts that already exist get the data at start; a new account gets it when it signs in. */
    @Override public void run(ApplicationArguments args) {
        if (!configured() || pilotEnabled) return;
        if (authEnabled) users.findAll().forEach(user -> seedFor(user.getId()));
        else seedFor(null);
    }

    /** Never fails the caller: a sign-in must not depend on test data. */
    public synchronized void seedFor(UUID owner) {
        if (!configured() || pilotEnabled) return;
        for (Path bundle : bundles()) {
            List<String> saved = new ArrayList<>();
            try {
                int[] added = Objects.requireNonNull(transaction.execute(status -> seed(bundle, owner, saved)));
                if (added[0] + added[1] + added[2] > 0)
                    LOG.info("Seed data ({}): {} photo(s), {} place(s), {} place link(s) added", bundle.getFileName(), added[0], added[1], added[2]);
            } catch (RuntimeException failure) {
                saved.forEach(key -> { try { storage.delete(key); } catch (RuntimeException ignored) { } });
                LOG.warn("Seed data ({}) not loaded ({})", bundle.getFileName(), failure.getClass().getSimpleName());
            }
        }
    }

    /** Photos, places and place links added from one bundle. */
    private int[] seed(Path directory, UUID owner, List<String> saved) {
        Map<String, Object> manifest;
        try { manifest = new ObjectMapper().readValue(Files.readAllBytes(directory.resolve("manifest.json")), new TypeReference<>() {}); }
        catch (java.io.IOException failure) { throw new IllegalStateException("manifest", failure); }

        int added = 0;
        // The owner's asset for each prepared inspection: loaded now, or already there.
        Map<String, UUID> own = new java.util.LinkedHashMap<>();
        for (Object item : manifest.get("photos") instanceof List<?> list ? list : List.of()) {
            if (!(item instanceof Map<?, ?> photo)) continue;
            UUID inspectionId = UUID.fromString(String.valueOf(photo.get("inspectionId")));
            var existing = inspections.findByInspectionId(inspectionId);
            if (existing.isPresent()) {
                UUID assetId = existing.get().getAssetId();
                if (assetId != null && assets.findById(assetId)
                        .map(asset -> Objects.equals(asset.getOwnerInstallationId(), owner)).orElse(false))
                    own.put(inspectionId.toString(), assetId);
                continue;
            }
            Path file = directory.resolve(String.valueOf(photo.get("file"))).normalize();
            if (!file.startsWith(directory)) throw new IllegalStateException("photo outside the seed folder");
            byte[] bytes;
            try { bytes = Files.readAllBytes(file); }
            catch (java.io.IOException failure) { throw new IllegalStateException("photo", failure); }
            String contentType = String.valueOf(photo.get("contentType"));
            Double latitude = number(photo.get("latitude")), longitude = number(photo.get("longitude"));
            UUID assetId = UUID.randomUUID();
            String key = storage.save(assetId, bytes, contentType);
            saved.add(key);
            ImageAsset asset = new ImageAsset(assetId, contentType, bytes.length, key, latitude, longitude,
                    photo.get("capturedAt") == null ? null : LocalDateTime.parse(String.valueOf(photo.get("capturedAt"))),
                    latitude != null && longitude != null ? "available" : "unavailable",
                    photo.get("labels") instanceof List<?> labels ? labels.stream().map(String::valueOf).toList() : List.of(),
                    "original", null, false);
            asset.assignOwner(owner);
            assets.save(asset);
            Inspection inspection = new Inspection(UUID.randomUUID(), "seed", assetId, null);
            inspection.update(inspectionId, "completed");
            inspections.save(inspection);
            own.put(inspectionId.toString(), assetId);
            added++;
        }

        // Places go to the account that owns the prepared photos; `inspectionIds` links a place's photos to it.
        int placesAdded = 0, linksAdded = 0;
        List<Object> listed = new ArrayList<>();
        if (manifest.get("place") != null) listed.add(manifest.get("place"));
        if (manifest.get("places") instanceof List<?> list) listed.addAll(list);
        if (owner != null && !own.isEmpty()) for (Object item : listed) {
            if (!(item instanceof Map<?, ?> place)) continue;
            String name = String.valueOf(place.get("name"));
            Double latitude = number(place.get("latitude")), longitude = number(place.get("longitude"));
            if (latitude == null || longitude == null) continue;
            SensitivePlace target = places.findAllByInstallationIdOrderByCreatedAtAsc(owner).stream()
                    .filter(candidate -> name.equals(candidate.getName())).findFirst().orElse(null);
            if (target == null) {
                target = places.save(new SensitivePlace(UUID.randomUUID(), owner, name, String.valueOf(place.get("category")),
                        latitude, longitude, place.get("radiusMeters") instanceof Number radius ? radius.intValue() : 500));
                placesAdded++;
            }
            for (Object id : place.get("inspectionIds") instanceof List<?> ids ? ids : List.of()) {
                UUID assetId = own.get(String.valueOf(id));
                if (assetId == null || links.findByPlaceIdAndAssetId(target.getId(), assetId).isPresent()) continue;
                links.save(new PlaceAssetLink(target.getId(), assetId));
                linksAdded++;
            }
        }
        return new int[]{added, placesAdded, linksAdded};
    }

    private static Double number(Object value) { return value instanceof Number number ? number.doubleValue() : null; }
}
