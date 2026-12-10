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
 * keep their names and meaning ({@code groups[].evidence} is one item per cue per photo there too); {@code reasons}, {@code edits}, {@code crossWarnings} and the
 * per-group {@code unit}/{@code crossCombinations} are added. The service names a photo by its
 * position in the request (1-based); here every such number becomes an asset id.
 */
final class CumulativeRemoteMapper {
    private CumulativeRemoteMapper() {}

    /**
     * A photo sent to the service, in request order. {@code cueTitles} are the titles its single-photo
     * inspection gave its cues ({@code riskFactors[].id -> title}), so a cue is named here as there.
     * {@code cueDisplays} are the card wordings of that inspection ({@code riskFactors[].id -> {title, reason}}),
     * for the cues that have one.
     */
    record Member(UUID assetId, UUID inspectionId, String contentHash, Map<String, String> cueTitles,
                  Map<String, Map<String, String>> cueDisplays) {
        Member(UUID assetId, UUID inspectionId, String contentHash, Map<String, String> cueTitles) { this(assetId, inspectionId, contentHash, cueTitles, Map.of()); }
        Member(UUID assetId, UUID inspectionId, String contentHash) { this(assetId, inspectionId, contentHash, Map.of(), Map.of()); }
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
            view.put("crossAnalysed", Boolean.TRUE.equals(group.get("analysed")));
            view.put("crossCombinations", maps(group.get("cross")).stream().map(combination -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("type", combination.get("type"));
                item.put("unit", combination.get("unit"));
                item.put("unitSource", combination.get("unitSource"));
                item.put("heldUntilVerified", Boolean.TRUE.equals(combination.get("capped")));
                item.put("members", strings(combination.get("members")));
                item.put("assetIds", assetsOf(combination.get("photos"), members));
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
     * {@code display} ({@code title}, {@code reason}) is added when the cue's single-photo inspection
     * has a card wording: what to show for the cue. {@code title} stays what tells cues apart.
     * Writing is named by its letters, the same in every photo it is read in; any other cue by the
     * title of its single-photo inspection. {@code specificity} is the strongest the cue reaches in
     * its photo: its own, or that of a combination within the photo ({@code combination}, its type).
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
                Map<String, String> wording = member.cueDisplays().get(cueId);
                if (wording != null) item.put("display", wording);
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
