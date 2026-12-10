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
                           "by":[{"label":"사진 간 조합 A8","photos":[1,2],"detail":["합성 이유.","지도에서 세어 보니 합성시 안에서 1곳이에요."]}]}],"left":[]},
                 "groups":[{"id":"P1","name":"합성 간판","photoIds":["%s","%s"],"L":1,"unit":"point","unitKo":"지점 하나","k":2,"w":1,"band":"500m",
                            "places":{"line":"지도에서 세어 보니 합성시 안에서 합성 종류 모두가 200m 안에 함께 있는 곳은 2곳이에요.","photos":[2],
                                      "map":{"verdict":"kept","decided":true,"count":2,"area":"합성시","areaAssumed":false,"upperBound":false,"steps":[],"note":null}},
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
        // A combination by its name, why it narrows and what the map count found; one text for a client that shows one.
        Map<?, ?> named = (Map<?, ?>) ((List<?>) warning.get("combinations")).get(0);
        assertEquals("combination", named.get("kind"));
        assertEquals("사진 간 조합 A8", named.get("name"));
        assertEquals(List.of("합성 이유.", "지도에서 세어 보니 합성시 안에서 1곳이에요."), named.get("detail"));
        assertEquals("사진 간 조합 A8\n합성 이유.\n지도에서 세어 보니 합성시 안에서 1곳이에요.", named.get("label"));
        // Every kind of place the group's photos show, counted together, comes last.
        Map<?, ?> places = (Map<?, ?>) ((List<?>) warning.get("combinations")).get(1);
        assertEquals("places", places.get("kind"));
        assertEquals(List.of(ASSET_2), places.get("assetIds"));
        assertTrue(String.valueOf(places.get("label")).endsWith("함께 있는 곳은 2곳이에요."));
        assertEquals(2, ((Map<?, ?>) places.get("mapCheck")).get("count"));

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

    @Test void addsWhatElseTheServiceFoundToTheReasons() {
        Map<String, Object> fields = CumulativeRemoteMapper.fields(answer("""
                {"algorithmVersion":"exposure-score-v4","score":50,"grade":"caution","A":0,"B":0.5,"sentences":[{"kind":"single","text":"합성 이유"}],"edits":[],
                 "residual":{"steps":0,"S":50,"SCross":50,"reopened":[],"left":[]},
                 "accumulation":{"alone":{"score":50,"grade":"caution","photoId":"%s","groupId":"P1"},"together":50,"grade":"caution","added":0,"cross":0,"text":"합성 비교 문장."},
                 "groups":[{"id":"P1","name":"합성 가게","photoIds":["%s","%s"],"L":1,"k":1,"band":"500m","repeat":0,"deciding":[],"crossStatus":"done","crossMap":"checked",
                            "places":{"line":"합성 장소 문장.","short":"합성 장소 짧은 문장.","photos":[1,2],"map":{"verdict":"kept","count":5,"steps":[]}},
                            "cross":[{"type":"A1","unit":"few","photos":[1,2],"members":[],"label":"합성 둘 조합","detail":["합성 이유.","합성시 안에서 최대 40곳이에요."],"short":"합성 둘 짧은 문장.","map":{"verdict":"kept","count":40,"steps":[]}},
                                     {"type":"A2","unit":"point","photos":[1,2],"members":[],"label":"합성 셋 조합","detail":["합성시 안에서 최대 3곳이에요."],"short":"합성 셋 짧은 문장.","map":{"verdict":"kept","count":3,"steps":[]}},
                                     {"type":"A1","unit":"few","photos":[1,2],"members":[],"label":"합성 넷 조합","detail":["합성시 안에서 최대 90곳이에요."],"map":{"verdict":"kept","count":90,"steps":[]}},
                                     {"type":"A1","unit":"few","photos":[1,2],"members":[],"label":"세지 않은 조합","detail":["합성 이유."],"map":null}]},
                           {"id":"P2","name":"다른 곳","photoIds":["%s"],"L":0.2,"k":1,"band":"500m","repeat":0,"deciding":[],"crossStatus":"pending","crossMap":null,"cross":[]}],
                 "excluded":{"missing":[],"notJudged":[]}}
                """.formatted(RUN_1, RUN_1, RUN_2, RUN_3)), MEMBERS);
        // The score's own reason, then one paragraph: the count with the fewest spots; and what is still running.
        assertEquals(List.of("합성 이유", "합성 셋 짧은 문장.", "사진을 함께 읽는 분석이 진행 중이에요. 1~2분 뒤 다시 실행하면 결과가 더해져요."), fields.get("reasons"));
        assertEquals(List.of("combination", "pending"), ((List<?>) fields.get("notes")).stream().map(note -> ((Map<?, ?>) note).get("kind")).toList());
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

    @Test void saysWhatACueIsInItsPhotoBesideTheNameThePhotosShare() {
        // The inspection of the first photo worded two of its cues (riskFactors[].display.title); the
        // second photo's inspection worded none.
        List<CumulativeRemoteMapper.Member> members = List.of(
                new CumulativeRemoteMapper.Member(ASSET_1, RUN_1, "hash-1", Map.of("clue-4", "합성 외관", "clue-1", "합성 상호", "clue-6", "합성 바닥"),
                        Map.of("clue-1", "합성 건물 간판 \"합성 간판\"", "clue-4", "합성 벽돌 아치형 정문", "clue-9", " ")),
                new CumulativeRemoteMapper.Member(ASSET_2, RUN_2, "hash-2"));
        Map<String, Object> fields = CumulativeRemoteMapper.fields(answer("""
                {"algorithmVersion":"exposure-score-v4","score":40,"grade":"caution","A":0.2,"B":0.3,"sentences":[],"edits":[],
                 "residual":{"steps":0,"S":40,"SCross":40,"reopened":[],"left":[]},
                 "priority":{"SBefore":40,"SAfter":20,"photos":[{"id":"%s","reduction":20,"share":20.0}]},
                 %s
                 "excluded":{"missing":[],"notJudged":[]}}
                """.formatted(RUN_1, GROUP_FOR_THE_CHECK)), members);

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

    @Test void saysWhichPhotosWereTakenAtTheSameSpot() {
        Map<String, Object> api = answer("""
                {"algorithmVersion":"exposure-score-v5","score":70,"grade":"medium","A":0.4,"B":0.5,"m":2,"sentences":[],"edits":[],"residual":{"steps":0,"S":70,"SCross":70,"reopened":[],"left":[]},
                 "groups":[{"id":"P1","name":"합성 간판","photoIds":["%s","%s"],"photos":[],"L":0.6,"unit":"few","unitKo":"몇 곳","k":2,"w":1,"band":"500m","repeat":0.4,"share":1,"analysed":false,"deciding":[],"cross":[]},
                           {"id":"P2","name":"장소 2","photoIds":["%s"],"photos":[],"L":0.2,"unit":"city","unitKo":"도시·구","k":1,"w":1,"band":"500m","repeat":0,"share":0,"analysed":false,"deciding":[],"cross":[]}],
                 "sameSpot":{"state":"partial","version":"same-spot-aliked-lightglue-v1","withinM":50,"threshold":34,"pairsWithin":3,"pairsChecked":2,"pairsLeft":1,"pairsFailed":0,"seconds":20.1,
                             "pairs":[{"photoIds":["%s","%s"],"metres":4,"score":238,"groupId":"P1"},{"photoIds":["%s","%s"],"metres":41,"score":37,"groupId":null},
                                      {"photoIds":["%s","unknown-record"],"metres":3,"score":90,"groupId":null}],
                             "sets":[{"photoIds":["%s","%s","%s"],"groupId":null},{"photoIds":["unknown-record"],"groupId":null}]},
                 "excluded":{"noClue":0,"noGps":0,"missing":[],"noGpsIds":[],"notJudged":[]}}
                """.formatted(RUN_1, RUN_2, RUN_3, RUN_1, RUN_2, RUN_2, RUN_3, RUN_1, RUN_1, RUN_2, RUN_3));
        Map<String, Object> fields = CumulativeRemoteMapper.fields(api, MEMBERS);
        Map<?, ?> spot = (Map<?, ?>) fields.get("sameSpot");
        assertEquals("partial", spot.get("status"));
        assertEquals(50, spot.get("radiusMeters"));
        assertEquals(List.of(3, 2, 1), List.of(spot.get("pairsWithin"), spot.get("pairsChecked"), spot.get("pairsLeft")));
        // Photos are named by asset id; a record nobody sent is left out, and with it a set of one.
        List<?> sets = (List<?>) spot.get("sets");
        assertEquals(1, sets.size());
        assertEquals(List.of(ASSET_1, ASSET_2, ASSET_3), ((Map<?, ?>) sets.get(0)).get("assetIds"));
        assertNull(((Map<?, ?>) sets.get(0)).get("groupId"));
        List<?> pairs = (List<?>) spot.get("pairs");
        assertEquals(2, pairs.size());
        Map<?, ?> first = (Map<?, ?>) pairs.get(0);
        assertEquals(List.of(ASSET_1, ASSET_2), first.get("assetIds"));
        assertEquals(4, first.get("distanceMeters"));
        assertEquals(238, first.get("score"));
        List<?> groups = (List<?>) fields.get("groups");
        assertEquals(((Map<?, ?>) groups.get(0)).get("groupId"), first.get("groupId"));
        assertEquals(3, spot.get("photoCount"));
        assertEquals("같은 자리에서 찍은 사진 모음 1개(사진 3장)를 찾았어요.", spot.get("text"));
        // The set lies in two groups, so neither group lists it.
        assertEquals(List.of(), ((Map<?, ?>) groups.get(0)).get("sameSpotSets"));
        // The score is what the service gave.
        assertEquals(70, fields.get("score"));

        // A set inside one group is that group's; a service without the check gives null.
        Map<String, Object> inside = answer("""
                {"score":70,"grade":"medium","groups":[{"id":"P1","name":"합성 간판","photoIds":["%s","%s"],"photos":[],"L":0.6,"k":2,"cross":[]}],
                 "sameSpot":{"state":"done","withinM":50,"pairsWithin":1,"pairsChecked":1,"pairsLeft":0,"pairs":[{"photoIds":["%s","%s"],"metres":4,"score":238,"groupId":"P1"}],"sets":[{"photoIds":["%s","%s"],"groupId":"P1"}]}}
                """.formatted(RUN_1, RUN_2, RUN_1, RUN_2, RUN_1, RUN_2));
        Map<?, ?> group = (Map<?, ?>) ((List<?>) CumulativeRemoteMapper.fields(inside, MEMBERS).get("groups")).get(0);
        assertEquals(List.of(List.of(ASSET_1, ASSET_2)), group.get("sameSpotSets"));
        Map<String, Object> none = answer("""
                {"score":70,"grade":"medium","groups":[{"id":"P1","name":"합성 간판","photoIds":["%s"],"photos":[],"L":0.6,"k":1,"cross":[]}],"sameSpot":{"state":"off"}}
                """.formatted(RUN_1));
        Map<String, Object> off = CumulativeRemoteMapper.fields(none, MEMBERS);
        assertNull(off.get("sameSpot"));
        assertEquals(List.of(), ((Map<?, ?>) ((List<?>) off.get("groups")).get(0)).get("sameSpotSets"));
    }
}
