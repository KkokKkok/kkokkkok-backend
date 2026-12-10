package com.kkokkkok.backend.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Turns the cumulative score service's answer (kkokkkok-multi-research-poc, POST /api/cumulative)
 * into the fields of a cumulative run snapshot. The fields the provisional calculation already gave
 * keep their names and meaning ({@code groups[].evidence} is one item per cue per photo there too); {@code reasons}, {@code edits}, {@code crossWarnings}, {@code accumulation} and the
 * per-group {@code unit}/{@code crossCombinations} are added. The service names a photo by its
 * position in the request (1-based); here every such number becomes an asset id.
 *
 * <p>The service analyses a group of photos it has not seen before in the background, so a run can
 * be answered before that is done. {@code groups[].crossStatus} says where a group stands
 * ({@code done}, {@code pending}, {@code failed}, {@code unavailable}, {@code single} for one photo,
 * {@code off}), {@code groups[].crossMapCheck} how far the map check of its combinations went
 * ({@code crossCombinations[].mapCheck} is what it found for one combination), and
 * {@code crossAnalysis} counts the groups by status. {@code sameSpot} and {@code groups[].sameSpotSets} say which
 * photos were taken at the same spot (see {@code sameSpot} below). A snapshot is what was known when the run was
 * made: a later run of the same photos carries what has been analysed since.
 */
final class CumulativeRemoteMapper {
    private CumulativeRemoteMapper() {}

    /**
     * A photo sent to the service, in request order. {@code cueTitles} are the titles its single-photo
     * inspection gave its cues ({@code riskFactors[].id -> title}), so a cue is named here as there.
     * {@code cueLabels} are the card wordings of that inspection ({@code riskFactors[].id -> display.title}):
     * what the cue is in this photo, as a noun phrase. Only the cues the inspection worded are in it.
     */
    record Member(UUID assetId, UUID inspectionId, String contentHash, Map<String, String> cueTitles, Map<String, String> cueLabels) {
        Member(UUID assetId, UUID inspectionId, String contentHash) { this(assetId, inspectionId, contentHash, Map.of(), Map.of()); }
        Member(UUID assetId, UUID inspectionId, String contentHash, Map<String, String> cueTitles) { this(assetId, inspectionId, contentHash, cueTitles, Map.of()); }

        /** {@code {"title": …}} as a single-photo result gives it, or null for a cue without a wording. */
        Map<String, Object> display(String cueId) {
            String label = cueLabels.get(cueId);
            return label == null || label.isBlank() ? null : Map.of("title", label);
        }
    }

    static Map<String, Object> fields(Map<String, Object> api, List<Member> members) {
        Map<String, Member> byInspection = new LinkedHashMap<>();
        members.forEach(member -> byInspection.put(member.inspectionId().toString(), member));

        boolean assessed = false;
        // The service's own group names ("G1", "P2") stay inside: a group id is a UUID, as before.
        Map<String, UUID> groupIds = new LinkedHashMap<>();
        List<Map<String, Object>> groups = new ArrayList<>();
        for (Map<String, Object> group : maps(api.get("groups"))) {
            List<Member> own = strings(group.get("photoIds")).stream().map(byInspection::get).filter(Objects::nonNull).toList();
            double specificity = number(group.get("L"));
            if (specificity > 0) assessed = true;
            Map<String, Object> view = new LinkedHashMap<>();
            UUID groupId = UUID.randomUUID();
            groupIds.put(String.valueOf(group.get("id")), groupId);
            view.put("groupId", groupId);
            view.put("name", group.get("name") + " · " + own.size() + "장");
            view.put("assetIds", own.stream().map(Member::assetId).toList());
            view.put("inspectionIds", own.stream().map(Member::inspectionId).distinct().toList());
            view.put("photoCount", own.size());
            view.put("independentPhotoCount", (int) own.stream().map(Member::contentHash).distinct().count());
            view.put("visitDays", (int) number(group.get("k")));
            view.put("locationGroupRadiusMeters", (int) CumulativeSpatialGrouper.RADIUS_METERS);
            view.put("placeDistanceBand", distanceBand(group.get("band")));
            view.put("specificity", specificity);
            view.put("riskLevel", CumulativePriority.riskLevel(specificity));
            view.put("repeatContribution", number(group.get("repeat")));
            view.put("evidence", evidence(group, byInspection, specificity));
            view.put("unit", group.get("unit"));
            view.put("unitLabel", group.get("unitKo"));
            boolean analysed = Boolean.TRUE.equals(group.get("analysed"));
            view.put("crossAnalysed", analysed);
            // A service that does not say (before the background analysis): analysed or not, as it was.
            view.put("crossStatus", group.get("crossStatus") instanceof String status ? status : analysed ? "done" : "off");
            view.put("crossMapCheck", group.get("crossMap"));
            view.put("crossCombinations", maps(group.get("cross")).stream().map(combination -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("type", combination.get("type"));
                item.put("unit", combination.get("unit"));
                item.put("unitSource", combination.get("unitSource"));
                item.put("heldUntilVerified", Boolean.TRUE.equals(combination.get("capped")));
                item.put("members", strings(combination.get("members")));
                item.put("assetIds", assetsOf(combination.get("photos"), members));
                Map<String, Object> check = mapCheck(combination.get("map"));
                if (check != null) item.put("mapCheck", check);
                return item;
            }).toList());
            groups.add(view);
        }

        Integer score = assessed ? (int) Math.round(number(api.get("score"))) : null;
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("algorithmVersion", String.valueOf(api.getOrDefault("algorithmVersion", "exposure-score")));
        fields.put("score", score);
        fields.put("scoreMeaning", "relative_score_not_probability");
        fields.put("mock", false);
        fields.put("scoreStatus", score == null ? "not_assessed" : "calculated");
        fields.put("scoreNotice", score == null
                ? "단독 검사에서 평가된 위치 단서가 없어 점수를 계산하지 않았어요."
                : "규칙 기반 상대 점수예요. 확률이나 주소 식별 결과가 아니며 규칙을 개선할 수 있어요.");
        fields.put("riskLevel", score == null ? "not_assessed" : String.valueOf(api.get("grade")));
        fields.put("repeatComponent", number(api.get("A")));
        fields.put("combinationComponent", number(api.get("B")));
        fields.put("groups", groups);
        fields.put("photoOrder", members.stream().map(Member::assetId).toList());
        Map<String, Object> residual = map(api.get("residual"));
        // What a client that draws only the reasons would otherwise not show: see notes().
        List<Map<String, Object>> notes = notes(api, residual);
        List<String> reasons = new ArrayList<>(maps(api.get("sentences")).stream().map(line -> String.valueOf(line.get("text"))).toList());
        notes.forEach(note -> reasons.add(String.valueOf(note.get("text"))));
        fields.put("reasons", reasons);
        fields.put("notes", notes);
        fields.put("edits", edits(api, byInspection, groupIds));
        fields.put("scoreAfterEdits", residual.get("S"));
        fields.put("scoreAfterEditsReadTogether", residual.get("SCross"));
        fields.put("crossWarnings", warnings(residual, members, groupIds, maps(api.get("groups"))));
        fields.put("accumulation", score == null ? null : accumulation(map(api.get("accumulation")), byInspection, groupIds));
        fields.put("crossAnalysis", crossAnalysis(groups));
        Map<String, Object> sameSpot = sameSpot(map(api.get("sameSpot")), byInspection, groupIds);
        fields.put("sameSpot", sameSpot);
        // Each group also carries its own sets, so a client that draws one group needs nothing else.
        for (Map<String, Object> group : groups)
            group.put("sameSpotSets", sameSpot == null ? List.of() : maps(sameSpot.get("sets")).stream()
                    .filter(set -> Objects.equals(set.get("groupId"), group.get("groupId"))).map(set -> set.get("assetIds")).toList());
        fields.put("protectionPriority", CumulativePriority.view(score, priority(api, byInspection), groups));
        return fields;
    }

    /** Photos the service could not use: no record of the inspection, or a record without the rule step. */
    static List<Map<String, Object>> exclusions(Map<String, Object> api, List<Member> members) {
        Map<String, Member> byInspection = new LinkedHashMap<>();
        members.forEach(member -> byInspection.put(member.inspectionId().toString(), member));
        Map<String, Object> excluded = map(api.get("excluded"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (String id : strings(excluded.get("missing"))) if (byInspection.containsKey(id))
            out.add(Map.of("assetId", byInspection.get(id).assetId(), "reason", "누적 분석 서버에서 사진 검사 기록을 찾지 못해 제외했어요."));
        for (String id : strings(excluded.get("notJudged"))) if (byInspection.containsKey(id))
            out.add(Map.of("assetId", byInspection.get(id).assetId(), "reason", "단서의 규칙 판정이 없는 검사라 점수에 반영하지 않았어요."));
        return out;
    }

    /**
     * One item per cue per photo, as the provisional calculation gives them: {@code assetId},
     * {@code inspectionId}, {@code cueId}, {@code title}, {@code specificity}; the strongest first.
     * Writing is named by its letters, the same in every photo it is read in; any other cue by the
     * title of its single-photo inspection. {@code specificity} is the strongest the cue reaches in
     * its photo: its own, or that of a combination within the photo ({@code combination}, its type).
     * {@code title} is the same for every photo that shows the same kind of cue, which is how photos
     * are counted as sharing one; {@code display.title} says what the cue is in this one photo (the
     * card wording of its inspection) and is left out when the inspection has none for the cue.
     * A service that does not list the cues per photo yet gives the deciding labels only, as before.
     */
    private static List<Map<String, Object>> evidence(Map<String, Object> group, Map<String, Member> byInspection, double groupSpecificity) {
        if (!(group.get("photos") instanceof List<?>))
            return strings(group.get("deciding")).stream()
                    .map(label -> Map.<String, Object>of("title", label, "specificity", groupSpecificity)).toList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> photo : maps(group.get("photos"))) {
            Member member = byInspection.get(String.valueOf(photo.get("id")));
            if (member == null) continue;
            for (Map<String, Object> clue : maps(photo.get("clues"))) {
                String cueId = String.valueOf(clue.get("clueId"));
                boolean writing = clue.get("text") instanceof String text && !text.isBlank();
                String inspected = member.cueTitles().get(cueId);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("assetId", member.assetId());
                item.put("inspectionId", member.inspectionId());
                item.put("cueId", cueId);
                item.put("title", writing || inspected == null || inspected.isBlank() ? String.valueOf(clue.get("label")) : inspected);
                if (member.display(cueId) != null) item.put("display", member.display(cueId));
                item.put("specificity", number(clue.get("s")));
                if (clue.get("combination") != null) item.put("combination", clue.get("combination"));
                out.add(item);
            }
        }
        out.sort((left, right) -> Double.compare(number(right.get("specificity")), number(left.get("specificity"))));
        return out;
    }

    /** The service's choice of photos to protect first, each photo by its asset id; null when it gives none. */
    private static CumulativePriority.Result priority(Map<String, Object> api, Map<String, Member> byInspection) {
        Map<String, Object> priority = map(api.get("priority"));
        List<CumulativePriority.Pick> picks = new ArrayList<>();
        for (Map<String, Object> photo : maps(priority.get("photos"))) {
            Member member = byInspection.get(String.valueOf(photo.get("id")));
            if (member != null) picks.add(new CumulativePriority.Pick(member.assetId(), (int) number(photo.get("reduction")), number(photo.get("share"))));
        }
        return priority.isEmpty() ? null
                : new CumulativePriority.Result((int) number(priority.get("SBefore")), (int) number(priority.get("SAfter")), picks);
    }

    private static List<Map<String, Object>> edits(Map<String, Object> api, Map<String, Member> byInspection, Map<String, UUID> groupIds) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> step : maps(api.get("edits"))) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("step", out.size() + 1);
            item.put("groupId", groupIds.get(String.valueOf(step.get("groupId"))));
            item.put("groupName", step.get("groupName"));
            item.put("label", step.get("label"));
            item.put("photoCount", (int) number(step.get("photos")));
            item.put("scoreBefore", step.get("SBefore"));
            item.put("scoreAfter", step.get("SAfter"));
            item.put("scoreAfterReadTogether", step.get("SAfterCross"));
            item.put("riskLevelAfter", step.get("grade"));
            item.put("text", step.get("text"));
            if (step.get("warning") != null) item.put("warning", step.get("warning"));
            // A key is "text|<letters>" (that writing, in every photo it is read in) or "<inspection id>|<clue id>".
            item.put("targets", strings(step.get("keys")).stream().map(key -> {
                Map<String, Object> target = new LinkedHashMap<>();
                int bar = key.indexOf('|');
                String head = bar < 0 ? key : key.substring(0, bar), tail = bar < 0 ? "" : key.substring(bar + 1);
                Member member = byInspection.get(head);
                if (member != null) { target.put("assetId", member.assetId()); target.put("cueId", tail); }
                else target.put("text", "text".equals(head) ? tail : key);
                return target;
            }).toList());
            out.add(item);
        }
        return out;
    }

    /**
     * Sentences beside the score's own reasons, each {@code {kind, text}} and each also a last line of
     * {@code reasons}, kept to one paragraph: what reading the photos together narrows the place down to,
     * as the map counted it. Of the combinations across photos ({@code combination}) and of every kind of
     * place the photos show ({@code places}), over all groups, the one count with the fewest spots is
     * said. A group that has a cross warning says its own there and is left out. {@code pending}: the
     * analysis across photos is still running, so a later run may say more.
     */
    private static List<Map<String, Object>> notes(Map<String, Object> api, Map<String, Object> residual) {
        List<Object> warned = maps(residual.get("reopened")).stream().map(group -> group.get("groupId")).toList();
        boolean pending = false;
        String kind = null, text = null;
        double fewest = Double.MAX_VALUE;
        for (Map<String, Object> group : maps(api.get("groups"))) {
            pending |= "pending".equals(group.get("crossStatus"));
            if (warned.contains(group.get("id"))) continue;
            List<Map<String, Object>> counted = new ArrayList<>(maps(group.get("cross")));
            Map<String, Object> places = new LinkedHashMap<>(map(group.get("places")));
            if (!places.isEmpty()) { places.put("places", true); counted.add(places); }
            for (Map<String, Object> item : counted) {
                if (!(map(item.get("map")).get("count") instanceof Number count) || !(item.get("short") instanceof String line) || line.isBlank()) continue;
                if (count.doubleValue() >= fewest) continue;
                fewest = count.doubleValue();
                kind = item.containsKey("places") ? "places" : "combination";
                text = line;
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        if (text != null) out.add(new LinkedHashMap<>(Map.of("kind", kind, "text", text)));
        if (pending) out.add(new LinkedHashMap<>(Map.of("kind", "pending", "text", "사진을 함께 읽는 분석이 진행 중이에요. 1~2분 뒤 다시 실행하면 결과가 더해져요.")));
        return out;
    }

    /**
     * The groups that photos read together narrow again once each photo is edited by itself. A
     * combination is {@code name} (its members in plain words), {@code detail} (why it narrows, and what a
     * map count of it found, as sentences) and {@code label}: the name and the sentences, one per line,
     * for a client that shows one text. When the service counted every kind of place the group's photos
     * show ({@code groups[].places}), that count is the last item ({@code kind: places}).
     */
    private static List<Map<String, Object>> warnings(Map<String, Object> residual, List<Member> members, Map<String, UUID> groupIds,
                                                      List<Map<String, Object>> serviceGroups) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> group : maps(residual.get("reopened"))) {
            List<Map<String, Object>> combinations = new ArrayList<>(maps(group.get("by")).stream().map(by -> {
                List<String> detail = strings(by.get("detail"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("kind", "combination");
                item.put("name", by.get("label"));
                item.put("detail", detail);
                item.put("label", detail.isEmpty() ? by.get("label") : by.get("label") + "\n" + String.join("\n", detail));
                item.put("assetIds", assetsOf(by.get("photos"), members));
                return item;
            }).toList());
            Map<String, Object> places = serviceGroups.stream().filter(candidate -> Objects.equals(candidate.get("id"), group.get("groupId")))
                    .findFirst().map(candidate -> map(candidate.get("places"))).orElse(Map.of());
            if (places.get("line") instanceof String line && !line.isBlank()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("kind", "places");
                item.put("name", "사진에 보이는 장소 전부");
                item.put("detail", List.of(line));
                item.put("label", "사진에 보이는 장소를 모두 겹치면: " + line);
                item.put("assetIds", assetsOf(places.get("photos"), members));
                Map<String, Object> check = mapCheck(places.get("map"));
                if (check != null) item.put("mapCheck", check);
                combinations.add(item);
            }
            String alone = unitName(number(group.get("ownL"))), together = unitName(number(group.get("L")));
            String how = maps(group.get("by")).stream()
                    .map(by -> "사진 " + String.join("·", strings(by.get("photos"))) + "을(를) 함께 보면 " + by.get("label"))
                    .reduce((left, right) -> left + ", " + right).orElse("사진을 함께 보면");
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("groupId", groupIds.get(String.valueOf(group.get("groupId"))));
            item.put("groupName", group.get("name"));
            item.put("unitAfterEdits", alone);
            item.put("unitReadTogether", together);
            item.put("combinations", combinations);
            item.put("text", "'" + group.get("name") + "': 사진 한 장씩 보고 편집하면 " + alone + "까지 내려가지만, "
                    + how + "(으)로 다시 " + together + "이(가) 돼요.");
            out.add(item);
        }
        return out;
    }

    /**
     * The score set against what one photo gives by itself: {@code alone} is the score of the photo that
     * gives the most away were it the only one, {@code together} the run's score, {@code added} the
     * difference (what having several photos adds), {@code addedReadTogether} what reading a place's
     * photos together adds on top. {@code afterEdits} is the same once the cues are erased photo by
     * photo ({@code together} there is {@code scoreAfterEdits}). Null when the service gives none.
     */
    private static Map<String, Object> accumulation(Map<String, Object> source, Map<String, Member> byInspection, Map<String, UUID> groupIds) {
        if (source.isEmpty()) return null;
        Map<String, Object> out = accumulationState(source, byInspection, groupIds);
        Map<String, Object> after = map(source.get("afterEdits"));
        if (!after.isEmpty()) {
            Map<String, Object> edited = accumulationState(after, byInspection, groupIds);
            edited.put("steps", (int) number(after.get("steps")));
            out.put("afterEdits", edited);
        }
        return out;
    }

    private static Map<String, Object> accumulationState(Map<String, Object> source, Map<String, Member> byInspection, Map<String, UUID> groupIds) {
        Map<String, Object> strongest = map(source.get("alone"));
        Member member = byInspection.get(String.valueOf(strongest.get("photoId")));
        Map<String, Object> alone = new LinkedHashMap<>();
        alone.put("score", (int) number(strongest.get("score")));
        alone.put("riskLevel", strongest.get("grade"));
        alone.put("assetId", member == null ? null : member.assetId());
        alone.put("groupId", groupIds.get(String.valueOf(strongest.get("groupId"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("alone", alone);
        out.put("together", (int) number(source.get("together")));
        out.put("riskLevel", source.get("grade"));
        out.put("added", (int) number(source.get("added")));
        out.put("addedReadTogether", (int) number(source.get("cross")));
        out.put("text", source.get("text"));
        return out;
    }

    /**
     * Photos taken at the same spot: the service compared, as images and without a language model, the
     * photos within {@code radiusMeters} of each other by GPS (kkokkkok-multi-research-poc
     * lib/same-spot.mjs). {@code sets} are the photos tied together, each an {@code assetIds} list and the
     * {@code groupId} they share (null when they lie in different groups); {@code pairs} are the single
     * comparisons that reached the threshold, with their {@code distanceMeters} and {@code score}.
     * {@code status}: {@code done}, {@code partial} (the service ran out of time; a later run has the
     * rest, {@code pairsLeft}), {@code unavailable} or {@code failed}. It changes no score. Null when the
     * service does not make the check.
     */
    private static Map<String, Object> sameSpot(Map<String, Object> source, Map<String, Member> byInspection, Map<String, UUID> groupIds) {
        if (!(source.get("state") instanceof String state) || "off".equals(state)) return null;
        List<Map<String, Object>> sets = new ArrayList<>(), pairs = new ArrayList<>();
        for (Map<String, Object> set : maps(source.get("sets"))) {
            List<UUID> assets = assetsOfIds(set.get("photoIds"), byInspection);
            if (assets.size() < 2) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("assetIds", assets);
            item.put("groupId", groupIds.get(String.valueOf(set.get("groupId"))));
            sets.add(item);
        }
        for (Map<String, Object> pair : maps(source.get("pairs"))) {
            List<UUID> assets = assetsOfIds(pair.get("photoIds"), byInspection);
            if (assets.size() != 2) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("assetIds", assets);
            item.put("groupId", groupIds.get(String.valueOf(pair.get("groupId"))));
            item.put("distanceMeters", (int) number(pair.get("metres")));
            item.put("score", (int) number(pair.get("score")));
            pairs.add(item);
        }
        int photos = (int) sets.stream().mapToLong(set -> ((List<?>) set.get("assetIds")).size()).sum();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", state);
        out.put("method", source.get("version"));
        out.put("radiusMeters", (int) number(source.get("withinM")));
        out.put("pairsWithin", (int) number(source.get("pairsWithin")));
        out.put("pairsChecked", (int) number(source.get("pairsChecked")));
        out.put("pairsLeft", (int) number(source.get("pairsLeft")));
        out.put("sets", sets);
        out.put("pairs", pairs);
        out.put("photoCount", photos);
        out.put("text", sets.isEmpty() ? null : "같은 자리에서 찍은 사진 모음 " + sets.size() + "개(사진 " + photos + "장)를 찾았어요.");
        return out;
    }

    /** Inspection ids as the service names photos, each as its asset id; an id nobody sent is left out. */
    private static List<UUID> assetsOfIds(Object ids, Map<String, Member> byInspection) {
        return strings(ids).stream().map(byInspection::get).filter(Objects::nonNull).map(Member::assetId).distinct().toList();
    }

    /** How many groups stand at each status the service can still change or has settled. */
    private static Map<String, Object> crossAnalysis(List<Map<String, Object>> groups) {
        Map<String, Object> counts = new LinkedHashMap<>();
        for (String status : List.of("done", "pending", "failed", "unavailable"))
            counts.put(status, (int) groups.stream().filter(group -> status.equals(group.get("crossStatus"))).count());
        return counts;
    }

    /**
     * What the map count of a combination found: in how many spots its members stand together, in which
     * area, and what was left after each member. {@code decided} false: counted, but the unit is still the
     * model's (the area was only assumed and the count is an upper bound). No place and no position; null
     * when the service counted nothing for the combination.
     */
    private static Map<String, Object> mapCheck(Object value) {
        Map<String, Object> map = map(value);
        if (map.isEmpty()) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("verdict", map.get("verdict"));
        out.put("decided", Boolean.TRUE.equals(map.get("decided")));
        out.put("count", map.get("count") instanceof Number count ? count.intValue() : null);
        out.put("area", map.get("area") instanceof String area ? area : null);
        out.put("areaAssumed", map.get("areaAssumed") instanceof Boolean assumed ? assumed : null);
        out.put("upperBound", map.get("upperBound") instanceof Boolean bound ? bound : null);
        out.put("steps", maps(map.get("steps")).stream().map(step -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("label", step.get("label"));
            item.put("count", step.get("count") instanceof Number count ? count.intValue() : null);
            item.put("skipped", Boolean.TRUE.equals(step.get("skipped")));
            return item;
        }).toList());
        out.put("text", map.get("note") instanceof String note ? note : null);
        return out;
    }

    private static List<UUID> assetsOf(Object indexes, List<Member> members) {
        List<UUID> out = new ArrayList<>();
        if (indexes instanceof List<?> list) for (Object value : list) {
            int index = value instanceof Number number ? number.intValue() : -1;
            if (index >= 1 && index <= members.size()) out.add(members.get(index - 1).assetId());
        }
        return out;
    }

    private static String unitName(double specificity) {
        return specificity >= 1 ? "지점 하나" : specificity >= 0.6 ? "몇 곳" : specificity >= 0.2 ? "도시·구" : "단서 없음";
    }

    private static String distanceBand(Object band) {
        return switch (String.valueOf(band)) {
            case "500m" -> "within_500m";
            case "1km" -> "within_1km";
            case "3km" -> "within_3km";
            default -> "over_3km";
        };
    }

    private static double number(Object value) { return value instanceof Number number ? number.doubleValue() : 0; }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) { return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of(); }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (value instanceof List<?> list) for (Object item : list) if (item instanceof Map<?, ?> map) out.add((Map<String, Object>) map);
        return out;
    }

    private static List<String> strings(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> list) for (Object item : list) if (item != null) out.add(String.valueOf(item));
        return out;
    }
}
