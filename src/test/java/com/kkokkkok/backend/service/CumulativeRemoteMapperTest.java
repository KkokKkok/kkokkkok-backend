package com.kkokkkok.backend.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kkokkkok.backend.client.CumulativeScoreClient;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

class CumulativeRemoteMapperTest {
    private static final UUID ASSET_1 = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001");
    private static final UUID ASSET_2 = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000002");
    private static final UUID ASSET_3 = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000003");
    private static final UUID RUN_1 = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000001");
    private static final UUID RUN_2 = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002");
    private static final UUID RUN_3 = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000003");
    private static final List<CumulativeRemoteMapper.Member> MEMBERS = List.of(
            new CumulativeRemoteMapper.Member(ASSET_1, RUN_1, "hash-1", Map.of("clue-4", "합성 외관", "clue-1", "합성 상호")),
            new CumulativeRemoteMapper.Member(ASSET_2, RUN_2, "hash-2"),
            new CumulativeRemoteMapper.Member(ASSET_3, RUN_3, "hash-3"));

    /** A synthetic answer in the service's shape (kkokkkok-multi-research-poc lib/cumulative.mjs). */
    private static Map<String, Object> answer(String json) {
        return new ObjectMapper().readValue(json, new TypeReference<>() {});
    }

    @Test void keepsTheExistingFieldsAndAddsReasonsEditsAndWarnings() {
        Map<String, Object> api = answer("""
                {"algorithmVersion":"exposure-score-v4","score":91,"grade":"high","A":0.5,"B":0.82,"m":2.5,
                 "sentences":[{"kind":"single","groupId":"P1","text":"'합성 간판'의 '합성 간판' 글자(으)로 장소를 확인할 수 있어요."}],
                 "edits":[{"groupId":"P1","groupName":"합성 간판","label":"'합성 간판' 글자","keys":["text|합성간판","%s|clue-4"],"photos":2,
                           "SBefore":91,"SAfter":70,"SAfterCross":80,"grade":"high","text":"'합성 간판' 사진 2장에서 '합성 간판' 글자을(를) 지우면 지점 하나 → 몇 곳, 점수 91 → 70",
                           "warning":"다만 사진 1·2을(를) 함께 보면 사진 간 조합 A8(으)로 여전히 지점 하나까지 좁혀져요."}],
                 "priority":{"SBefore":91,"SAfter":60,"photos":[{"id":"%s","reduction":21,"share":20.6},{"id":"%s","reduction":10,"share":10.4}]},
                 "residual":{"steps":1,"S":70,"SCross":80,"reopened":[{"groupId":"P1","name":"합성 간판","L":1,"ownL":0.6,
                           "by":[{"label":"사진 간 조합 A8","photos":[1,2]}]}],"left":[]},
                 "groups":[{"id":"P1","name":"합성 간판","photoIds":["%s","%s"],"L":1,"unit":"point","unitKo":"지점 하나","k":2,"w":1,"band":"500m",
                            "photos":[{"id":"%s","clues":[{"clueId":"clue-4","key":"%s|clue-4","label":"시각 단서(gate)","text":null,"s":0.6,"unit":"few","combination":null},
                                                           {"clueId":"clue-1","key":"text|합성간판","label":"'합성 간판' 글자","text":"합성 간판","s":1,"unit":"point","combination":null}]},
                                      {"id":"%s","clues":[{"clueId":"clue-2","key":"text|합성간판","label":"'합성 간판' 글자","text":"합성 간판","s":1,"unit":"point","combination":null},
                                                           {"clueId":"clue-7","key":"%s|clue-7","label":"시각 단서(wall)","text":null,"s":0.6,"unit":"few","combination":"A2"}]}],
                            "repeat":0.5,"share":1,"analysed":true,"deciding":["'합성 간판' 글자"],
                            "cross":[{"type":"A8","unit":"point","unitByModel":"few","capped":false,"unitSource":"map","photos":[1,2],"members":["'합성 간판' 글자","gate appearance"],"reason":"r",
                                      "map":{"verdict":"raised","decided":true,"count":1,"area":"합성시","areaAssumed":false,"upperBound":true,
                                             "steps":[{"label":"합성 체인","count":3,"skipped":false},{"label":"합성 가게","count":null,"skipped":true}],"note":"합성시 안에서 1곳입니다."}}]},
                           {"id":"P2","name":"장소 2","photoIds":["%s"],"photos":[{"id":"%s","clues":[]}],"L":0,"unit":null,"unitKo":"단서 없음","k":0,"w":0,"band":null,"repeat":0,"share":0,"analysed":false,"deciding":[],"cross":[]}],
                 "excluded":{"noClue":1,"noGps":0,"missing":[],"noGpsIds":[],"notJudged":["%s"]}}
                """.formatted(RUN_1, RUN_2, RUN_1, RUN_1, RUN_2, RUN_1, RUN_1, RUN_2, RUN_2, RUN_3, RUN_3, RUN_3));

        Map<String, Object> fields = CumulativeRemoteMapper.fields(api, MEMBERS);
        assertEquals("exposure-score-v4", fields.get("algorithmVersion"));
        assertEquals(91, fields.get("score"));
        assertEquals("calculated", fields.get("scoreStatus"));
        assertEquals("high", fields.get("riskLevel"));
        assertEquals(0.5, fields.get("repeatComponent"));
        assertEquals(0.82, fields.get("combinationComponent"));
        assertEquals(List.of(ASSET_1, ASSET_2, ASSET_3), fields.get("photoOrder"));
        assertEquals(1, ((List<?>) fields.get("reasons")).size());
        assertEquals(70, fields.get("scoreAfterEdits"));
        assertEquals(80, fields.get("scoreAfterEditsReadTogether"));

        Map<?, ?> group = (Map<?, ?>) ((List<?>) fields.get("groups")).get(0);
        assertTrue(group.get("groupId") instanceof UUID);
        assertEquals("합성 간판 · 2장", group.get("name"));
        assertEquals(List.of(ASSET_1, ASSET_2), group.get("assetIds"));
        assertEquals(2, group.get("independentPhotoCount"));
        assertEquals(2, group.get("visitDays"));
        assertEquals("within_500m", group.get("placeDistanceBand"));
        // One item per cue per photo, the strongest first: writing by its letters (the same title in both
        // photos), another cue by its inspection's title, or by the service's label when that has none.
        List<?> evidence = (List<?>) group.get("evidence");
        assertEquals(List.of(
                Map.of("assetId", ASSET_1, "inspectionId", RUN_1, "cueId", "clue-1", "title", "'합성 간판' 글자", "specificity", 1.0),
                Map.of("assetId", ASSET_2, "inspectionId", RUN_2, "cueId", "clue-2", "title", "'합성 간판' 글자", "specificity", 1.0),
                Map.of("assetId", ASSET_1, "inspectionId", RUN_1, "cueId", "clue-4", "title", "합성 외관", "specificity", 0.6),
                Map.of("assetId", ASSET_2, "inspectionId", RUN_2, "cueId", "clue-7", "title", "시각 단서(wall)", "specificity", 0.6, "combination", "A2")),
                evidence);
        assertEquals(List.of(), ((Map<?, ?>) ((List<?>) fields.get("groups")).get(1)).get("evidence"));
        assertEquals("high", group.get("riskLevel"));
        assertEquals("not_assessed", ((Map<?, ?>) ((List<?>) fields.get("groups")).get(1)).get("riskLevel"));

        // The service's choice of photos to protect first, each with its riskiest cue from the evidence.
        Map<?, ?> priority = (Map<?, ?>) fields.get("protectionPriority");
        assertEquals(91, priority.get("scoreBefore"));
        assertEquals(60, priority.get("scoreAfter"));
        assertEquals(List.of(
                Map.of("assetId", ASSET_2, "scoreReduction", 21, "scoreReductionExact", 20.6, "groupId", group.get("groupId"), "inspectionId", RUN_2,
                        "topCueTitle", "'합성 간판' 글자", "cueCount", 2, "riskLevel", "high"),
                Map.of("assetId", ASSET_1, "scoreReduction", 10, "scoreReductionExact", 10.4, "groupId", group.get("groupId"), "inspectionId", RUN_1,
                        "topCueTitle", "'합성 간판' 글자", "cueCount", 2, "riskLevel", "high")),
                priority.get("photos"));
        Map<?, ?> combination = (Map<?, ?>) ((List<?>) group.get("crossCombinations")).get(0);
        assertEquals(List.of(ASSET_1, ASSET_2), combination.get("assetIds"));
        assertEquals("map", combination.get("unitSource"));
        // What the map count of the combination found: no place and no position.
        Map<String, Object> check = new java.util.LinkedHashMap<>();
        check.put("verdict", "raised");
        check.put("decided", true);
        check.put("count", 1);
        check.put("area", "합성시");
        check.put("areaAssumed", false);
        check.put("upperBound", true);
        Map<String, Object> skipped = new java.util.LinkedHashMap<>();
        skipped.put("label", "합성 가게");
        skipped.put("count", null);
        skipped.put("skipped", true);
        check.put("steps", List.of(Map.of("label", "합성 체인", "count", 3, "skipped", false), skipped));
        check.put("text", "합성시 안에서 1곳입니다.");
        assertEquals(check, combination.get("mapCheck"));
        assertEquals("over_3km", ((Map<?, ?>) ((List<?>) fields.get("groups")).get(1)).get("placeDistanceBand"));

        Map<?, ?> edit = (Map<?, ?>) ((List<?>) fields.get("edits")).get(0);
        assertEquals(1, edit.get("step"));
        assertEquals(group.get("groupId"), edit.get("groupId"));
        assertEquals(70, edit.get("scoreAfter"));
        assertEquals(2, edit.get("photoCount"));
        assertEquals(List.of(Map.of("text", "합성간판"), Map.of("assetId", ASSET_1, "cueId", "clue-4")), edit.get("targets"));
        assertTrue(String.valueOf(edit.get("warning")).contains("함께 보면"));

        Map<?, ?> warning = (Map<?, ?>) ((List<?>) fields.get("crossWarnings")).get(0);
        assertEquals(group.get("groupId"), warning.get("groupId"));
        assertEquals("몇 곳", warning.get("unitAfterEdits"));
        assertEquals("지점 하나", warning.get("unitReadTogether"));
        assertEquals(List.of(ASSET_1, ASSET_2), ((Map<?, ?>) ((List<?>) warning.get("combinations")).get(0)).get("assetIds"));
        assertTrue(String.valueOf(warning.get("text")).contains("사진 1·2을(를) 함께 보면"));

        assertEquals(List.of(Map.of("assetId", ASSET_3, "reason", "단서의 규칙 판정이 없는 검사라 점수에 반영하지 않았어요.")),
                CumulativeRemoteMapper.exclusions(api, MEMBERS));
    }

    @Test void givesNoScoreWhenNoGroupHasAClue() {
        Map<String, Object> fields = CumulativeRemoteMapper.fields(answer("""
                {"algorithmVersion":"exposure-score-v4","score":0,"grade":"low","A":0,"B":0,"sentences":[],"edits":[],
                 "residual":{"steps":0,"S":0,"SCross":0,"reopened":[],"left":[]},
                 "groups":[{"id":"P1","name":"장소 1","photoIds":["%s"],"L":0,"k":0,"band":"500m","repeat":0,"deciding":[],"cross":[]}],
                 "excluded":{"missing":[],"notJudged":[]}}
                """.formatted(RUN_1)), MEMBERS);
        assertNull(fields.get("score"));
        assertEquals(List.of(), ((Map<?, ?>) fields.get("protectionPriority")).get("photos"));
        assertNull(((Map<?, ?>) fields.get("protectionPriority")).get("scoreBefore"));
        // A service that lists no cues per photo: the deciding labels, as before.
        assertEquals(List.of(), ((Map<?, ?>) ((List<?>) fields.get("groups")).get(0)).get("evidence"));
        assertEquals("not_assessed", fields.get("scoreStatus"));
        assertEquals("not_assessed", fields.get("riskLevel"));
    }

    @Test void saysWhereTheAnalysisAcrossPhotosStands() {
        // Two photos the service has not analysed together yet, one photo alone, and a group of an
        // answer from before the service said (analysed or not is all it gave).
        Map<String, Object> fields = CumulativeRemoteMapper.fields(answer("""
                {"algorithmVersion":"exposure-score-v4","score":20,"grade":"low","A":0,"B":0.2,"sentences":[],"edits":[],
                 "residual":{"steps":0,"S":20,"SCross":20,"reopened":[],"left":[]},
                 "groups":[{"id":"P1","name":"장소 1","photoIds":["%s","%s"],"L":0.2,"k":2,"band":"500m","repeat":0,"deciding":[],"cross":[],"analysed":false,"crossStatus":"pending","crossMap":null},
                           {"id":"P2","name":"장소 2","photoIds":["%s"],"L":0.2,"k":1,"band":"1km","repeat":0,"deciding":[],"cross":[],"analysed":false,"crossStatus":"single","crossMap":null},
                           {"id":"G1","name":"장소 3","photoIds":[],"L":0.2,"k":1,"band":"1km","repeat":0,"deciding":[],"cross":[],"analysed":true,"crossMap":"budget"}],
                 "excluded":{"missing":[],"notJudged":[]}}
                """.formatted(RUN_1, RUN_2, RUN_3)), MEMBERS);
        List<?> groups = (List<?>) fields.get("groups");
        assertEquals(List.of("pending", "single", "done"), groups.stream().map(group -> ((Map<?, ?>) group).get("crossStatus")).toList());
        assertFalse((Boolean) ((Map<?, ?>) groups.get(0)).get("crossAnalysed"));
        assertNull(((Map<?, ?>) groups.get(0)).get("crossMapCheck"));
        assertEquals("budget", ((Map<?, ?>) groups.get(2)).get("crossMapCheck"));
        assertEquals(Map.of("done", 1, "pending", 1, "failed", 0, "unavailable", 0), fields.get("crossAnalysis"));
        // A service that does not set the score against one photo: nothing is made up.
        assertNull(fields.get("accumulation"));
    }

    @Test void setsTheScoreAgainstOnePhotoByItself() {
        Map<String, Object> fields = CumulativeRemoteMapper.fields(answer("""
                {"algorithmVersion":"exposure-score-v4","score":75,"grade":"high","A":0.5,"B":0.5,"sentences":[],"edits":[],
                 "residual":{"steps":1,"S":22,"SCross":54,"reopened":[],"left":[]},
                 "accumulation":{"alone":{"score":50,"grade":"caution","photoId":"%s","groupId":"P1"},"together":75,"grade":"high","added":25,"cross":0,"text":"지금",
                                 "afterEdits":{"steps":1,"alone":{"score":13,"grade":"low","photoId":"%s","groupId":"P1"},"together":22,"grade":"low","added":9,"cross":32,"text":"편집 뒤"}},
                 "groups":[{"id":"P1","name":"합성 가게","photoIds":["%s","%s"],"L":1,"k":2,"band":"500m","repeat":0.5,"deciding":[],"cross":[],"analysed":true,"crossStatus":"done","crossMap":"checked"}],
                 "excluded":{"missing":[],"notJudged":[]}}
                """.formatted(RUN_1, RUN_2, RUN_1, RUN_2)), MEMBERS);
        Object groupId = ((Map<?, ?>) ((List<?>) fields.get("groups")).get(0)).get("groupId");
        Map<?, ?> now = (Map<?, ?>) fields.get("accumulation");
        assertEquals(Map.of("score", 50, "riskLevel", "caution", "assetId", ASSET_1, "groupId", groupId), now.get("alone"));
        assertEquals(List.of(75, "high", 25, 0, "지금"), List.of(now.get("together"), now.get("riskLevel"), now.get("added"), now.get("addedReadTogether"), now.get("text")));
        Map<?, ?> after = (Map<?, ?>) now.get("afterEdits");
        assertEquals(ASSET_2, ((Map<?, ?>) after.get("alone")).get("assetId"));
        assertEquals(List.of(1, 22, 9, 32, "편집 뒤"), List.of(after.get("steps"), after.get("together"), after.get("added"), after.get("addedReadTogether"), after.get("text")));
        assertEquals(fields.get("scoreAfterEdits"), after.get("together"));
    }

    private static final String GROUP_FOR_THE_CHECK = """
            "groups":[{"id":"P1","name":"합성 가게","photoIds":["%s","%s"],"L":0.6,"k":2,"band":"500m","repeat":0.2,"deciding":[],"cross":[],
                       "photos":[{"id":"%s","clues":[{"clueId":"clue-1","key":"text|합성간판","label":"'합성 간판' 글자","text":"합성 간판","s":0.6,"unit":"few","combination":null},
                                                      {"clueId":"clue-4","key":"%s|clue-4","label":"시각 단서(gate)","text":null,"s":0.2,"unit":"city","combination":null}]}]}],
            """.formatted(RUN_1, RUN_2, RUN_1, RUN_1);

    @Test void givesThePersonCheckByAssetAndCue() {
        UUID edit = UUID.fromString("dddddddd-0000-4000-8000-000000000001");
        List<CumulativeRemoteMapper.Member> members = List.of(
                new CumulativeRemoteMapper.Member(ASSET_1, RUN_1, "hash-1", Map.of("clue-4", "합성 외관", "clue-1", "합성 상호", "clue-6", "합성 바닥")),
                new CumulativeRemoteMapper.Member(ASSET_2, RUN_2, "hash-2", Map.of(), new CumulativeRemoteMapper.Covered(edit, List.of("clue-2", "clue-3"))),
                new CumulativeRemoteMapper.Member(ASSET_3, RUN_3, "hash-3"));
        // The answer names three records and the same writing in another photo; one is of a photo the
        // run does not hold. "lat" stands for anything the block is not meant to carry.
        Map<String, Object> fields = CumulativeRemoteMapper.fields(answer("""
                {"algorithmVersion":"exposure-score-v4","score":40,"grade":"caution","A":0.2,"B":0.3,"sentences":[],"edits":[],
                 "residual":{"steps":0,"S":40,"SCross":40,"reopened":[],"left":[]},
                 %s
                 "personCheck":{"state":"done","version":"person-check-v1","question":2,"questionsMax":3,"verdict":"exposed","reach":"near","asks":1,"found":1,"advice":"edit",
                   "counts":{"photos":2,"records":7,"texts":3,"edited":1,"takenOut":2},"lat":10.5,
                   "suggestions":[
                     {"why":"named","rank":1,"photoId":"%s","evidenceId":"ev-1","clueIds":["clue-1"],"subject":"sign","aspect":"text","text":"합성 간판","risk":"medium","unit":"few","region":true,"action":"cover"},
                     {"why":"named","rank":2,"photoId":"%s","evidenceId":"ev-5","clueIds":["clue-4","clue-6","clue-8"],"subject":"gate","aspect":"appearance","text":null,"risk":"low","unit":"city","region":false,"action":"remove_photo"},
                     {"why":"named","rank":3,"photoId":"99999999-0000-4000-8000-000000000009","evidenceId":"ev-2","clueIds":["clue-1"],"subject":"sign","aspect":"text","text":"x","risk":"low","unit":"city","region":false,"action":"cover"},
                     {"why":"same_text","rank":null,"photoId":"%s","evidenceId":"ev-2","clueIds":["clue-7"],"subject":"sign","aspect":"text","text":"합성 간판","risk":"medium","unit":"few","region":false,"action":"cover"}],
                   "photosToRemove":["%s"],"text":"합성 확인 문장","zoneM":1000,"photoIds":["%s","%s"],"excluded":{"far":1}},
                 "excluded":{"missing":[],"notJudged":[]}}
                """.formatted(GROUP_FOR_THE_CHECK, RUN_1, RUN_1, RUN_2, RUN_2, RUN_1, RUN_2)), members);

        Map<?, ?> check = (Map<?, ?>) fields.get("personCheck");
        assertEquals(List.of("done", "person-check-v1", 2, 3, "exposed", "near", 1, 1, "edit", "합성 확인 문장"),
                List.of(check.get("status"), check.get("version"), check.get("question"), check.get("questionsMax"), check.get("verdict"),
                        check.get("reach"), check.get("asks"), check.get("found"), check.get("advice"), check.get("text")));
        assertEquals(Map.of("photos", 2, "records", 7, "texts", 3, "edited", 1, "takenOut", 2), check.get("counts"));
        assertEquals(List.of(ASSET_1, ASSET_2), check.get("assetIds"));
        assertEquals(1, check.get("farPhotoCount"));
        assertEquals(1000, check.get("zoneRadiusMeters"));
        assertEquals(List.of(ASSET_2), check.get("assetIdsToRemove"));
        assertEquals(List.of(Map.of("assetId", ASSET_2, "editId", edit, "cueIds", List.of("clue-2", "clue-3"))), check.get("appliedEdits"));

        // A record of a photo the run does not hold is left out; the others keep their order.
        List<?> suggestions = (List<?>) check.get("suggestions");
        assertEquals(3, suggestions.size());
        Map<?, ?> first = (Map<?, ?>) suggestions.get(0), second = (Map<?, ?>) suggestions.get(1), third = (Map<?, ?>) suggestions.get(2);
        assertEquals(List.of("named", 1, ASSET_1, RUN_1, "ev-1", "sign", "text", "합성 간판", "caution", "few", true, "cover"),
                List.of(first.get("why"), first.get("rank"), first.get("assetId"), first.get("inspectionId"), first.get("evidenceId"), first.get("subject"),
                        first.get("aspect"), first.get("text"), first.get("riskLevel"), first.get("unit"), first.get("hasRegion"), first.get("action")));
        // A cue is named as the run's group names it (writing by its letters), else as the inspection
        // does, and by nothing when neither knows it.
        assertEquals(List.of(Map.of("cueId", "clue-1", "title", "'합성 간판' 글자")), first.get("cues"));
        List<?> cues = (List<?>) second.get("cues");
        assertEquals(List.of(Map.of("cueId", "clue-4", "title", "합성 외관"), Map.of("cueId", "clue-6", "title", "합성 바닥")), cues.subList(0, 2));
        assertEquals("clue-8", ((Map<?, ?>) cues.get(2)).get("cueId"));
        assertNull(((Map<?, ?>) cues.get(2)).get("title"));
        assertEquals(List.of("low", false, "remove_photo"), List.of(second.get("riskLevel"), second.get("hasRegion"), second.get("action")));
        assertNull(second.get("text"));
        assertEquals(List.of("same_text", ASSET_2), List.of(third.get("why"), third.get("assetId")));
        assertNull(third.get("rank"));

        // Nothing of the service's own ids for photos, and nothing the block is not meant to carry.
        String json = new ObjectMapper().writeValueAsString(check);
        assertFalse(json.contains("photoId") || json.contains("clueIds") || json.contains("\"lat\"") || json.contains("10.5"));
    }

    @Test void saysWhatACueIsInItsPhotoBesideTheNameThePhotosShare() {
        // The inspection of the first photo worded two of its cues (riskFactors[].display.title); the
        // second photo's inspection worded none.
        List<CumulativeRemoteMapper.Member> members = List.of(
                new CumulativeRemoteMapper.Member(ASSET_1, RUN_1, "hash-1", Map.of("clue-4", "합성 외관", "clue-1", "합성 상호", "clue-6", "합성 바닥"), null,
                        Map.of("clue-1", "합성 건물 간판 \"합성 간판\"", "clue-4", "합성 벽돌 아치형 정문", "clue-9", " ")),
                new CumulativeRemoteMapper.Member(ASSET_2, RUN_2, "hash-2"));
        Map<String, Object> fields = CumulativeRemoteMapper.fields(answer("""
                {"algorithmVersion":"exposure-score-v4","score":40,"grade":"caution","A":0.2,"B":0.3,"sentences":[],"edits":[],
                 "residual":{"steps":0,"S":40,"SCross":40,"reopened":[],"left":[]},
                 "priority":{"SBefore":40,"SAfter":20,"photos":[{"id":"%s","reduction":20,"share":20.0}]},
                 %s
                 "personCheck":{"state":"done","verdict":"exposed",
                   "suggestions":[
                     {"why":"named","rank":1,"photoId":"%s","evidenceId":"ev-5","clueIds":["clue-4","clue-6"],"subject":"gate","aspect":"appearance","text":null,"risk":"low","unit":"city","region":false,"action":"remove_photo"},
                     {"why":"same_text","rank":null,"photoId":"%s","evidenceId":"ev-2","clueIds":["clue-7"],"subject":"sign","aspect":"text","text":"합성 간판","risk":"medium","unit":"few","region":false,"action":"cover"}],
                   "photoIds":["%s","%s"]},
                 "excluded":{"missing":[],"notJudged":[]}}
                """.formatted(RUN_1, GROUP_FOR_THE_CHECK, RUN_1, RUN_2, RUN_1, RUN_2)), members);

        // The title stays the name photos are counted by; the wording is put beside it.
        Map<?, ?> group = (Map<?, ?>) ((List<?>) fields.get("groups")).get(0);
        assertEquals(List.of(
                Map.of("assetId", ASSET_1, "inspectionId", RUN_1, "cueId", "clue-1", "title", "'합성 간판' 글자",
                        "display", Map.of("title", "합성 건물 간판 \"합성 간판\""), "specificity", 0.6),
                Map.of("assetId", ASSET_1, "inspectionId", RUN_1, "cueId", "clue-4", "title", "합성 외관",
                        "display", Map.of("title", "합성 벽돌 아치형 정문"), "specificity", 0.2)),
                group.get("evidence"));
        // A photo to protect first is named by what its strongest cue is in it.
        Map<?, ?> pick = (Map<?, ?>) ((List<?>) ((Map<?, ?>) fields.get("protectionPriority")).get("photos")).get(0);
        assertEquals("합성 건물 간판 \"합성 간판\"", pick.get("topCueTitle"));
        // A suggested cue too; a cue without a wording has the title only.
        List<?> suggestions = (List<?>) ((Map<?, ?>) fields.get("personCheck")).get("suggestions");
        assertEquals(List.of(Map.of("cueId", "clue-4", "title", "합성 외관", "display", Map.of("title", "합성 벽돌 아치형 정문")),
                Map.of("cueId", "clue-6", "title", "합성 바닥")), ((Map<?, ?>) suggestions.get(0)).get("cues"));
        assertFalse(((Map<?, ?>) ((List<?>) ((Map<?, ?>) suggestions.get(1)).get("cues")).get(0)).containsKey("display"));
    }

    @Test void saysWhereThePersonCheckStands() {
        String head = """
                {"algorithmVersion":"exposure-score-v4","score":40,"grade":"caution","A":0.2,"B":0.3,"sentences":[],"edits":[],
                 "residual":{"steps":0,"S":40,"SCross":40,"reopened":[],"left":[]},
                 %s
                 "excluded":{"missing":[],"notJudged":[]}""".formatted(GROUP_FOR_THE_CHECK);

        // Asked for now: a later run of the same photos carries the verdict.
        Map<?, ?> pending = (Map<?, ?>) CumulativeRemoteMapper.fields(answer(head + """
                ,"personCheck":{"state":"pending","photoIds":["%s","%s"],"excluded":{"far":0}}}""".formatted(RUN_1, RUN_2)), MEMBERS).get("personCheck");
        assertEquals("pending", pending.get("status"));
        assertEquals(List.of(ASSET_1, ASSET_2), pending.get("assetIds"));
        assertFalse(pending.containsKey("suggestions") || pending.containsKey("verdict"));
        assertEquals(List.of(), pending.get("appliedEdits"));

        Map<?, ?> safe = (Map<?, ?>) CumulativeRemoteMapper.fields(answer(head + """
                ,"personCheck":{"state":"done","version":"person-check-v1","question":3,"questionsMax":3,"verdict":"safe","reach":"miss","asks":3,"found":0,"advice":null,
                  "counts":{"photos":2,"records":4,"texts":1,"edited":3,"takenOut":2},"suggestions":[],"photosToRemove":[],"text":"합성 안전 문장",
                  "photoIds":["%s","%s"],"excluded":{"far":0}}}""".formatted(RUN_1, RUN_2)), MEMBERS).get("personCheck");
        assertEquals(List.of("done", "safe", "miss", 3, 0), List.of(safe.get("status"), safe.get("verdict"), safe.get("reach"), safe.get("asks"), safe.get("found")));
        assertTrue(safe.containsKey("advice"));
        assertNull(safe.get("advice"));

        // Between the two: no answer inside the marking place, the answers in the ring around it.
        Map<?, ?> narrowed = (Map<?, ?>) CumulativeRemoteMapper.fields(answer(head + """
                ,"personCheck":{"state":"done","version":"person-check-v3","question":1,"questionsMax":3,"verdict":"narrowed","reach":"area","asks":3,"found":0,"nearby":3,"advice":"optional",
                  "counts":{"photos":2,"records":4,"texts":1,"edited":0,"takenOut":2},
                  "suggestions":[{"why":"named","rank":1,"photoId":"%s","evidenceId":"ev-1","clueIds":["clue-1"],"subject":"sign","aspect":"text","text":"합성 간판","risk":"low","unit":"city","region":false,"action":"cover"}],
                  "photosToRemove":[],"text":"합성 근처 문장","zoneM":1000,"nearM":3000,
                  "photoIds":["%s","%s"],"excluded":{"far":0}}}""".formatted(RUN_1, RUN_1, RUN_2)), MEMBERS).get("personCheck");
        assertEquals(List.of("done", "narrowed", "area", 3, 0, 3, "optional", 1000, 3000),
                List.of(narrowed.get("status"), narrowed.get("verdict"), narrowed.get("reach"), narrowed.get("asks"), narrowed.get("found"), narrowed.get("nearby"),
                        narrowed.get("advice"), narrowed.get("zoneRadiusMeters"), narrowed.get("nearRadiusMeters")));
        assertEquals(1, ((List<?>) narrowed.get("suggestions")).size());
        assertEquals(List.of(), narrowed.get("assetIdsToRemove"));
        assertEquals(List.of(), safe.get("suggestions"));
        assertEquals(List.of(), safe.get("assetIdsToRemove"));

        Map<?, ?> limit = (Map<?, ?>) CumulativeRemoteMapper.fields(answer(head + """
                ,"personCheck":{"state":"limit","questions":3,"questionsMax":3,"last":{"verdict":"exposed","reach":"area"},"advice":"remove_photos",
                  "photoIds":["%s","%s"],"excluded":{"far":0}}}""".formatted(RUN_1, RUN_2)), MEMBERS).get("personCheck");
        assertEquals(List.of("limit", 3, 3, "remove_photos"), List.of(limit.get("status"), limit.get("questions"), limit.get("questionsMax"), limit.get("advice")));
        assertEquals(Map.of("verdict", "exposed", "reach", "area"), limit.get("last"));

        Map<?, ?> failed = (Map<?, ?>) CumulativeRemoteMapper.fields(answer(head + """
                ,"personCheck":{"state":"failed","code":"grading_incomplete","photoIds":["%s","%s"],"excluded":{"far":0}}}""".formatted(RUN_1, RUN_2)), MEMBERS).get("personCheck");
        assertEquals(List.of("failed", "grading_incomplete"), List.of(failed.get("status"), failed.get("code")));

        Map<?, ?> nothing = (Map<?, ?>) CumulativeRemoteMapper.fields(answer(head + """
                ,"personCheck":{"state":"nothing","counts":{"photos":2,"records":0,"edited":5,"takenOut":3},"photoIds":["%s","%s"],"excluded":{"far":0}}}""".formatted(RUN_1, RUN_2)), MEMBERS).get("personCheck");
        assertEquals("nothing", nothing.get("status"));
        assertEquals(Map.of("photos", 2, "records", 0, "edited", 5, "takenOut", 3), nothing.get("counts"));

        // A service from before the check: off, as the service itself says when the check is not set up.
        Map<?, ?> absent = (Map<?, ?>) CumulativeRemoteMapper.fields(answer(head + "}"), MEMBERS).get("personCheck");
        assertEquals("off", absent.get("status"));
        assertEquals(List.of(), absent.get("assetIds"));
        assertEquals(0, absent.get("farPhotoCount"));
    }

    /**
     * The real service, only when asked for: CUMULATIVE_LIVE_URL (its address) and CUMULATIVE_LIVE_IDS
     * (comma-separated inspection ids it has records of). Coordinates here are synthetic.
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "CUMULATIVE_LIVE_URL", matches = ".+")
    void mapsTheRealServicesAnswer() {
        List<String> ids = List.of(System.getenv("CUMULATIVE_LIVE_IDS").split(","));
        List<CumulativeScoreClient.Photo> photos = new java.util.ArrayList<>();
        List<CumulativeRemoteMapper.Member> members = new java.util.ArrayList<>();
        for (String id : ids) {
            photos.add(new CumulativeScoreClient.Photo(id.trim(), photos.size() + 1, 10.0 + (photos.size() % 2) * 0.0003, 20.0, "2026-01-0" + (1 + photos.size() % 3)));
            members.add(new CumulativeRemoteMapper.Member(UUID.randomUUID(), UUID.fromString(id.trim()), "hash-" + id.trim()));
        }
        Map<String, Object> api = new CumulativeScoreClient(System.getenv("CUMULATIVE_LIVE_URL"), 30).score(10.0, 20.0, photos);
        Map<String, Object> fields = CumulativeRemoteMapper.fields(api, members);
        String json = new ObjectMapper().writeValueAsString(fields);
        System.out.println("LIVE cumulative: version=" + fields.get("algorithmVersion") + " score=" + fields.get("score")
                + " risk=" + fields.get("riskLevel") + " groups=" + ((List<?>) fields.get("groups")).size()
                + " reasons=" + ((List<?>) fields.get("reasons")).size() + " edits=" + ((List<?>) fields.get("edits")).size()
                + " warnings=" + ((List<?>) fields.get("crossWarnings")).size()
                + " excluded=" + CumulativeRemoteMapper.exclusions(api, members).size());
        assertEquals("exposure-score-v4", fields.get("algorithmVersion"));
        assertFalse(((List<?>) fields.get("groups")).isEmpty());
        assertEquals(ids.size(), ((List<?>) fields.get("groups")).stream().mapToInt(group -> ((List<?>) ((Map<?, ?>) group).get("assetIds")).size()).sum());
        assertFalse(json.contains("\"lat\""));
        assertFalse(json.contains("\"lon\""));
    }
}
