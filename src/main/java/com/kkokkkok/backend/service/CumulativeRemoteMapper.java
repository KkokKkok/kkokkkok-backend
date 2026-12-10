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
 * {@code crossAnalysis} counts the groups by status. A snapshot is what was known when the run was
 * made: a later run of the same photos carries what has been analysed since.
 *
 * <p>{@code personCheck} is the service's check of the marking place (the area within
 * {@code zoneRadiusMeters} of the place the user marked), made in the background the same way:
 * whether the photos near the place, read together, still give the place away once the cues that are
 * high alone are covered and the edits sent with the photos ({@link Covered}) are applied.
 */
final class CumulativeRemoteMapper {
    private CumulativeRemoteMapper() {}

    /**
     * A photo sent to the service, in request order. {@code cueTitles} are the titles its single-photo
     * inspection gave its cues ({@code riskFactors[].id -> title}), so a cue is named here as there.
     * {@code covered} is the edit whose cues went with the photo as {@code edited}, or null.
     * {@code cueLabels} are the card wordings of that inspection ({@code riskFactors[].id -> display.title}):
     * what the cue is in this photo, as a noun phrase. Only the cues the inspection worded are in it.
     */
    record Member(UUID assetId, UUID inspectionId, String contentHash, Map<String, String> cueTitles, Covered covered, Map<String, String> cueLabels) {
        Member(UUID assetId, UUID inspectionId, String contentHash) { this(assetId, inspectionId, contentHash, Map.of(), null, Map.of()); }
        Member(UUID assetId, UUID inspectionId, String contentHash, Map<String, String> cueTitles) { this(assetId, inspectionId, contentHash, cueTitles, null, Map.of()); }
        Member(UUID assetId, UUID inspectionId, String contentHash, Map<String, String> cueTitles, Covered covered) { this(assetId, inspectionId, contentHash, cueTitles, covered, Map.of()); }

        /** {@code {"title": …}} as a single-photo result gives it, or null for a cue without a wording. */
        Map<String, Object> display(String cueId) {
            String label = cueLabels.get(cueId);
            return label == null || label.isBlank() ? null : Map.of("title", label);
        }
    }

    /** A protection edit of a photo and the cues of its inspection ({@code riskFactors[].id}) it covered. */
    record Covered(UUID editId, List<String> cueIds) {}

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
        fields.put("reasons", maps(api.get("sentences")).stream().map(line -> String.valueOf(line.get("text"))).toList());
        fields.put("edits", edits(api, byInspection, groupIds));
        Map<String, Object> residual = map(api.get("residual"));
        fields.put("scoreAfterEdits", residual.get("S"));
        fields.put("scoreAfterEditsReadTogether", residual.get("SCross"));
        fields.put("crossWarnings", warnings(residual, members, groupIds));
        fields.put("accumulation", score == null ? null : accumulation(map(api.get("accumulation")), byInspection, groupIds));
        fields.put("crossAnalysis", crossAnalysis(groups));
        fields.put("personCheck", personCheck(map(api.get("personCheck")), members, byInspection, groups));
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

    private static List<Map<String, Object>> warnings(Map<String, Object> residual, List<Member> members, Map<String, UUID> groupIds) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> group : maps(residual.get("reopened"))) {
            List<Map<String, Object>> combinations = maps(group.get("by")).stream().map(by -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("label", by.get("label"));
                item.put("assetIds", assetsOf(by.get("photos"), members));
                return item;
            }).toList();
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
     * The service's person-level check, a photo by its asset id and a clue by its inspection's cue id.
     * {@code status} is the service's state: {@code done} (with {@code verdict}: {@code exposed},
     * {@code narrowed}: no answer inside the marking place, one within {@code nearRadiusMeters} of the
     * marked point, or {@code safe}), {@code pending} (asked for now: a later run of the same photos carries the
     * verdict), {@code failed} ({@code code}), {@code unavailable} (no model credential),
     * {@code single} (fewer than two photos near the place), {@code nothing} (no record is left to
     * read), {@code too_large}, {@code limit} (the photos were asked about as often as allowed:
     * {@code last}, {@code advice}) and {@code off} (a service without the check).
     *
     * <p>{@code suggestions} are the records to deal with first: those the answer named ({@code why:
     * named}, by {@code rank}) and the same writing in other photos ({@code same_text}). Each names the
     * cues it was made from ({@code cues}: the ids to hand to an edit), what it is ({@code subject},
     * {@code aspect}, {@code text} for writing) and what to do ({@code action}: {@code cover}, or
     * {@code remove_photo} for what an edit cannot cover). {@code hasRegion} says whether the
     * inspection has a box for every one of those cues. {@code appliedEdits} are the edits whose cues
     * were sent as covered. The block holds no position and nothing of the answer the service got.
     */
    private static Map<String, Object> personCheck(Map<String, Object> source, List<Member> members,
                                                   Map<String, Member> byInspection, List<Map<String, Object>> groups) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", source.get("state") instanceof String state ? state : "off");
        for (String key : List.of("version", "question", "questions", "questionsMax", "verdict", "reach", "asks", "found", "nearby", "advice", "code", "text")) {
            Object value = source.get(key);
            if (source.containsKey(key) && (value == null || value instanceof String || value instanceof Number)) out.put(key, value);
        }
        // The radius of the marking place the service checked: the photos inside it were read together.
        if (source.get("zoneM") instanceof Number zone) out.put("zoneRadiusMeters", zone.intValue());
        // The ring around it: an answer outside the marking place and inside the ring is "narrowed".
        if (source.get("nearM") instanceof Number ring) out.put("nearRadiusMeters", ring.intValue());
        if (source.get("counts") instanceof Map<?, ?>) {
            Map<String, Object> counts = new LinkedHashMap<>();
            map(source.get("counts")).forEach((key, value) -> { if (value instanceof Number number) counts.put(key, number.intValue()); });
            out.put("counts", counts);
        }
        if (source.get("last") instanceof Map<?, ?>) {
            Map<String, Object> last = new LinkedHashMap<>();
            last.put("verdict", map(source.get("last")).get("verdict"));
            last.put("reach", map(source.get("last")).get("reach"));
            out.put("last", last);
        }
        if (source.get("suggestions") instanceof List<?>) {
            // A cue is named as the run's groups name it (writing by its letters), else as its inspection does.
            Map<String, String> shown = new LinkedHashMap<>();
            for (Map<String, Object> group : groups) for (Map<String, Object> item : maps(group.get("evidence")))
                if (item.get("assetId") != null && item.get("cueId") != null)
                    shown.putIfAbsent(item.get("assetId") + "|" + item.get("cueId"), String.valueOf(item.get("title")));
            List<Map<String, Object>> suggestions = new ArrayList<>();
            for (Map<String, Object> suggestion : maps(source.get("suggestions"))) {
                Member member = byInspection.get(String.valueOf(suggestion.get("photoId")));
                if (member == null) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("why", suggestion.get("why"));
                item.put("rank", suggestion.get("rank"));
                item.put("assetId", member.assetId());
                item.put("inspectionId", member.inspectionId());
                item.put("evidenceId", suggestion.get("evidenceId"));
                item.put("cues", strings(suggestion.get("clueIds")).stream().map(cueId -> {
                    String grouped = shown.get(member.assetId() + "|" + cueId), inspected = member.cueTitles().get(cueId);
                    Map<String, Object> cue = new LinkedHashMap<>();
                    cue.put("cueId", cueId);
                    cue.put("title", grouped != null ? grouped : inspected == null || inspected.isBlank() ? null : inspected);
                    if (member.display(cueId) != null) cue.put("display", member.display(cueId));
                    return cue;
                }).toList());
                item.put("subject", suggestion.get("subject"));
                item.put("aspect", suggestion.get("aspect"));
                item.put("text", suggestion.get("text"));
                // The service's own word for the middle grade is "medium"; a run calls it "caution".
                item.put("riskLevel", "medium".equals(suggestion.get("risk")) ? "caution" : suggestion.get("risk"));
                item.put("unit", suggestion.get("unit"));
                item.put("hasRegion", Boolean.TRUE.equals(suggestion.get("region")));
                item.put("action", suggestion.get("action"));
                suggestions.add(item);
            }
            out.put("suggestions", suggestions);
            out.put("assetIdsToRemove", strings(source.get("photosToRemove")).stream().map(byInspection::get)
                    .filter(Objects::nonNull).map(Member::assetId).toList());
        }
        // The photos the check read: those within reach of the place whose inspection has rule judgements.
        out.put("assetIds", strings(source.get("photoIds")).stream().map(byInspection::get)
                .filter(Objects::nonNull).map(Member::assetId).toList());
        out.put("farPhotoCount", (int) number(map(source.get("excluded")).get("far")));
        out.put("appliedEdits", members.stream().filter(member -> member.covered() != null).map(member -> {
            Map<String, Object> edit = new LinkedHashMap<>();
            edit.put("assetId", member.assetId());
            edit.put("editId", member.covered().editId());
            edit.put("cueIds", member.covered().cueIds());
            return edit;
        }).toList());
        return out;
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
