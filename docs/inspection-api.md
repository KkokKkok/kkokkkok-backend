# 검사 API·분석 드라이버 개발 계약

현재 개발 엔드포인트의 기계 판독용 스키마는 [OpenAPI 초안](openapi.yaml)에 있습니다. 둘 다 미확정 파이프라인·운영 계약을 포함하지 않는 개발용 문서입니다.

## 이미지 자산·개발용 갤러리

검사 흐름과 별도로 `POST /api/assets`가 업로드된 사진을 개발용 갤러리에 보관합니다. multipart 필드 `photo`는 필수이며 JPEG/PNG/WebP, 최대 10MB입니다. `labels`는 선택 반복 필드로 최대 10개, 각 40자까지 지정할 수 있습니다. 이 값은 집·회사 등 사진에 붙이는 분류 태그이며 위치 좌표나 민감 장소 정보가 아닙니다. 추후 누적 분석에 활용할 예정이며 현재 단독 분석 요청에는 따로 전달하지 않습니다. 파일은 기본 `./private-data/assets`에 저장되고, H2에는 UUID·MIME 형식·크기·EXIF에서 추출한 선택 메타데이터·태그가 기록됩니다. `ASSET_STORAGE_ROOT`로 파일 경로를 바꿀 수 있습니다.

예시 응답:

```json
{
  "assetId":"11111111-1111-4111-8111-111111111111",
  "contentType":"image/jpeg",
  "sizeBytes":4,
  "locationStatus":"unavailable",
  "capturedAt":null,
  "labels":["집"],
  "assetRole":"original",
  "parentAssetId":null,
  "mock":false,
  "createdAt":"2026-10-30T08:00:00Z"
}
```

`GET /api/assets`는 목록, `GET /api/assets/{assetId}`는 상세, `GET /api/assets/{assetId}/content`는 비공개 이미지 바이트를 돌려줍니다. 라벨은 `PUT /api/assets/{assetId}/labels`에 `{"labels":["집"]}`로 교체하며, 자산 삭제는 `DELETE /api/assets/{assetId}`입니다(분석 기록·보호 편집·장소 연결도 함께 삭제, 아래 참고). 수정 자산은 `assetRole=edited`, `parentAssetId`에 원본 자산 ID를 표시합니다. EXIF가 없거나 읽을 수 없는 경우에도 업로드는 성공하고 `locationStatus`는 `unavailable`이 됩니다. GPS 좌표와 파일 저장 키는 일반 응답에 포함하지 않습니다.

현재 구현은 로컬 개발용 저장 방식이며 사진 갤러리는 아직 설치 단위로 격리되지 않습니다. 누적 분석의 민감 장소·실행 이력은 `X-Installation-Id`별로 구분하지만, 이 헤더는 로그인 인증이 아닙니다. 이 계약을 다중 사용자 프로덕션 API로 간주하지 않습니다. 자산 삭제 뒤 분석 기록을 처리하는 규칙은 후속 설계 대상입니다.

앱은 먼저 `/api/assets`로 사진을 저장하고 `POST /api/inspections`에 `assetId`를 전달한다. Spring은 파일을 불러와 선택한 분석 드라이버에 넘기며 작업 메타데이터와 `assetId`를 JPA/H2에 저장한다. 기존 PoC의 `/api/analysis-jobs`와 자동 호환되지 않는다. 단독 분석의 최종 점수·사용자 계정 인증은 포함되지 않는다. 누적 분석 점수는 아래의 임시 규칙 API만 제공한다.

## 개발용 stub 드라이버

로컬에서 요청·응답 흐름을 확인할 때는 `ANALYSIS_PROVIDER=stub`을 사용한다(기본값). 이 드라이버는 사진 바이트를 분석하지 않고 고정된 합성 단서 하나와 예시 위험 점수를 반환하며, 응답에 `mock: true`, `pipelineVersion: "stub-v1"`, 모의 결과 안내를 넣는다. 실제 사진·모델·정확도는 검증하지 않는다.

실제 분석 서버 어댑터는 `ANALYSIS_PROVIDER=node`를 지정하고 `NODE_ANALYSIS_BASE_URL`, `NODE_ANALYSIS_API_KEY`를 설정해야 한다. 사진을 외부 AI 분석으로 전송하려면 사용자가 전송에 동의한 뒤 `NODE_ANALYSIS_EXTERNAL_IMAGE_CONSENT=true`로 명시적으로 활성화한다. 기본값은 비활성화다. 이 설정은 현재 개발용 단일 사용자 흐름이며, 최종 사용자 동의 UX를 대체하지 않는다. 앱과 API 경로는 분석기 선택에 의존하지 않도록 `AnalysisClient` 인터페이스를 경계로 둔다.

## 공통

- 기본 Spring 요청에는 `X-App-Api-Key`가 필요하다. 단일 사용자 개발 환경용 공유 키이며 사용자 계정 인증이 아니다. 로컬 에뮬레이터 연동 시에만 `SPRING_PROFILES_ACTIVE=local` 프로필로 키 검사를 끌 수 있으며 서버를 loopback에 바인딩한다. 여러 사용자의 데이터는 이 구조로 격리되지 않으므로 다중 사용자 서비스 전 인증/소유권 검증을 구현한다.
- Spring → 분석 서버: 설정된 `X-Analysis-Api-Key`와 동의 설정 `X-Analysis-Consent: true`를 전달한다. 분석 서버는 둘 다 확인해야 한다. 촬영 위치 보완 입력은 Spring의 비공개 검사 기록에만 저장하며 사진의 보이는 픽셀만 분석하는 모델에 전달하지 않는다. 사진의 촬영 좌표(EXIF GPS 또는 사용자가 지정한 좌표)가 있으면 `latitude`, `longitude`로 분석 서버에 함께 보낸다(2026-12-09 추가). 분석 서버는 이 좌표를 모델과 지도 서비스에 보내지 않고, 이름 검색 결과와의 거리 계산에만 쓰며, 기록과 로그에 남기지 않는다.
- 응답: JSON, `Cache-Control: no-store`. 사진·주소·응답·비밀키는 로그에 남기지 않는다.
- ID는 UUID. 분석 이미지 좌표는 `analysis-normalized`, bbox는 `[x1,y1,x2,y2]`, 각 값 0~1. GPS는 bbox null.

## POST /api/inspections

`application/json`, 필수 헤더 `Idempotency-Key: <UUID>`.

| 필드 | 규칙 |
|---|---|
| assetId | 필수 UUID. `/api/assets`에서 업로드한 자산이어야 함. 서버가 저장된 이미지와 내부 EXIF를 로드 |
| locationFallback | 선택, 최대 120자. EXIF GPS가 없을 때만 적용하는 사용자의 촬영 위치 텍스트 |

현재 `stub`은 사진 내용과 EXIF를 분석하지 않습니다. 앱은 `assetId`와 선택적 `locationFallback`을 보내고 Spring이 저장된 사진을 분석 드라이버에 전달합니다. EXIF GPS가 있으면 서버가 이를 우선하며 수동 입력값을 버립니다. GPS가 없을 때만 최대 120자의 사용자가 입력한 촬영 위치를 Spring의 비공개 검사 기록에 보관합니다. 이는 위치 검색이나 지오코딩을 뜻하지 않습니다. 사진의 보이는 픽셀만 분석하는 Node 모델에는 이 위치 텍스트를 전달하지 않습니다. 사진 태그는 분석 요청에 포함하지 않습니다.

Spring `ANALYSIS_PROVIDER=node`의 단독 요청은 Node의 `/api/inspections`에 multipart `photo`와 동일한 `Idempotency-Key`를 보냅니다. API Key와 외부 전송 동의 헤더도 중계합니다. Node 결과의 `riskSummary`, `riskFactors`, bbox와 기타 분석 상세는 Spring이 전달합니다. 현재 연결 서버가 최종 점수를 만들지 않으므로 `riskSummary.score`는 `null`이며 앱은 미산정 상태로 표시합니다. 현재 Feature Discovery에서 bbox가 제공되지 않으면 앱은 영역을 표시하지 않고 관찰 설명만 보여줍니다. 이 응답 모양은 기초 연결용이고 API 계약은 파이프라인 합의 후 갱신합니다.

## 누적 분석 개발 API (v1 provisional)

누적 실행은 등록 장소와 연결한 저장 사진의 최신 완료 단독 검사를 다시 읽어 계산합니다. 앱은 첫 실행 때 UUID `X-Installation-Id`를 만들어 앱 내부에 저장하고 아래 장소·누적 이력 요청에 함께 보냅니다. 이 식별자는 로그인이나 갤러리 전체의 사용자 소유권 검사를 대신하지 않습니다.

민감 장소 좌표는 로그인 모드(`AUTH_ENABLED=true`)에서만 본인에게 돌려주고, 설치 ID로만 구분하는 모드에서는 응답에 내보내지 않습니다. 사진 촬영 좌표는 원본 EXIF를 우선 사용합니다. EXIF가 없는 사진은 `PUT /api/assets/{assetId}/capture-location`에 사용자가 직접 입력한 위도·경도와 `source: manual`을 보냅니다. 원본 EXIF를 덮어쓰지 않고 직접 입력 위치를 별도 필드로 보관하며, 응답의 `locationStatus`는 `manual`이 됩니다. 민감 장소 좌표를 사진 촬영 좌표 대신 넣지 않습니다. 앱은 사용자가 주소를 검색해 고르면 그 주소의 좌표(`/api/geocoding/search` 결과)를 이 API로 보냅니다.

EXIF 촬영 날짜가 없는 사진은 `PUT /api/assets/{assetId}/captured-date`에 `{"capturedDate":"2026-10-05"}`처럼 연·월·일만 보냅니다. 1900-01-01 이전이나 미래 날짜(UTC 기준 하루 여유)는 `400 INVALID_CAPTURED_DATE`입니다. 원본 EXIF를 덮어쓰지 않고 별도 필드로 보관하며, 응답과 누적 분석의 `capturedAt`은 직접 입력한 날짜의 `00:00:00`(예: `"2026-10-05T00:00:00"`)이 됩니다. 누적 분석의 방문 일수는 이 날짜를 사용하고, 날짜가 전혀 없으면 업로드 날짜를 씁니다.

```http
POST /api/places
X-Installation-Id: 11111111-1111-4111-8111-111111111111
Content-Type: application/json
```

```json
{"name":"우리 집","category":"home","latitude":37.5001,"longitude":127.0001,"radiusMeters":300,"address":"서울 중구 세종대로 110"}
```

`address`는 사용자가 지도에서 고른 주소 표시용 문자열로 선택 항목이며 최대 200자입니다. 장소 응답은 `placeId`, 이름, 종류, 반경, 생성 시각을 포함합니다. 로그인 모드에서는 인증된 소유자에게 `latitude`, `longitude`, `address`도 포함해 다른 기기에서도 같은 장소를 지도에 표시할 수 있게 합니다. 다른 사용자의 장소는 404입니다. 설치 ID 모드에서는 검증되지 않은 헤더만으로 좌표가 노출되지 않도록 좌표와 주소를 응답하지 않습니다. 장소 응답은 `Cache-Control: no-store`입니다. 저장 사진을 `POST /api/places/{placeId}/assets`의 `{"assetId":"..."}`로 한 장씩 연결합니다. 한 사진을 여러 민감 장소에 연결할 수 있습니다.

누적 분석은 `POST /api/cumulative-runs`로 동기 실행합니다. 단독 모델을 다시 실행하지 않고 최신 완료 결과를 재사용합니다.

```json
{"placeId":"22222222-2222-4222-8222-222222222222","assetIds":["33333333-3333-4333-8333-333333333333"]}
```

결과에는 `runId`, `algorithmVersion`, 점수 상태, 그룹과 근거, 제외 사유가 들어가며 전체 스냅샷을 H2에 저장합니다. `GET /api/cumulative-runs/{runId}`는 이후에도 당시 결과를 그대로 돌려줍니다. `GET /api/cumulative-runs/place/{placeId}`로 해당 장소의 실행 기록을 확인할 수 있습니다. 점수 버전은 `cumulative-score-v1-provisional`로, 단독 분석의 `humanRisk`(있으면 우선) 또는 `modelRisk`를 지점 단위 1.0, 주의/중간 0.6, 낮음 0.2로 임시 대응합니다. 실제 위치 특정도 분류 규칙으로 확정된 값이 아니므로 상대 점수로만 표시하고 확률로 해석하지 않습니다. 평가된 단서가 하나도 없으면 0점이 아니라 `score: null`, `scoreStatus: not_assessed`를 반환합니다.

### 누적 점수 서비스 연결 (선택)

`CUMULATIVE_SCORE_BASE_URL`(예: `http://127.0.0.1:3020`)을 설정하면 점수 계산을 누적 점수 서비스(`kkokkkok-multi-research-poc`의 `POST /api/cumulative`)에 맡깁니다. 설정하지 않으면 위의 임시 계산을 그대로 씁니다.

- 요청에는 등록 장소와 사진의 좌표가 들어가고 서비스에는 인증이 없으므로 loopback 주소(`127.0.0.1`, `localhost`)만 받습니다. 다른 주소면 서버가 뜨지 않습니다. 서비스의 응답과 저장되는 스냅샷에는 좌표가 없습니다.
- 서버는 사진마다 분석 서버의 검사 ID, 촬영 좌표, 촬영일(없으면 저장일)을 보냅니다. 서비스는 그 검사 ID의 단독 분석 기록에서 단서의 규칙 판정을 읽습니다. 응답을 만드는 동안에는 모델이나 지도를 호출하지 않습니다.
- 보호 편집을 한 사진은 그 편집이 가린 단서 ID도 함께 보냅니다(`edited`). 지금 보내는 검사에서 만든 편집 가운데 가장 최근에 완료된 것 하나를 쓰고, 모의 편집, 끝나지 않은 편집, 그 사진의 다른 검사에서 만든 편집은 쓰지 않습니다(단서 ID는 검사마다 따로 매겨집니다). 이 값은 아래 `personCheck`에만 쓰이고 점수는 바꾸지 않습니다. 앱이 보내는 요청(`placeId`, `assetIds`)은 그대로입니다.
- 사진 간 조합은 서비스가 뒤에서 분석합니다. 처음 보는 사진 묶음(2장 이상)은 응답을 먼저 보내고 그 뒤에 분석하므로, 그 실행의 스냅샷에는 조합이 없습니다(`crossStatus: pending`). 같은 사진으로 다시 실행하면 그동안 분석된 조합이 들어갑니다. 이미 분석된 묶음은 다시 묻지 않습니다.
  - `groups[].crossStatus`: `done`(분석됨), `pending`(분석 중이거나 곧 시작), `failed`(지난 시도가 실패, 잠시 뒤 다시 시도), `unavailable`(서비스에 모델 키가 없어 새로 분석하지 않음), `single`(사진 한 장), `off`(이 기능이 없는 서비스).
  - `groups[].crossCombinations[].mapCheck`: 그 조합을 지도에서 센 결과입니다(세지 않았으면 없음). `verdict`(`raised`, `kept`, `lowered`, `unverifiable`, `missed`, `budget`), `decided`(지도 개수로 단위를 정했는지. `false`면 개수는 있지만 단위는 모델 판정이고 `unitSource`가 `model`입니다), `count`(조합이 함께 있는 곳의 수), `area`(찾은 범위의 이름), `areaAssumed`(사진에 지역 단서가 없어 가정한 범위인지), `upperBound`(모양처럼 지도가 가리지 못하는 조건이 있어 실제로 맞는 곳은 더 적을 수 있는지), `steps[{label, count, skipped}]`(조건을 하나씩 겹칠 때마다 남은 곳), `text`(한 문장 설명). 후보 장소와 좌표는 없습니다.
  - `groups[].crossMapCheck`: 조합을 지도로 센 정도입니다. `checked`(모두 셈), `budget`(호출 상한에 닿아 일부를 세지 못함), `not_checked`(지도 키 없음 등), 조합이 없으면 `null`. 세지 못한 조합은 모델 판정을 유지하고, 규칙표 밖 조합은 지점 하나로 올리지 않습니다.
  - `crossAnalysis`: 상태별 그룹 수(`done`, `pending`, `failed`, `unavailable`). `pending`이 0보다 크면 다시 실행했을 때 결과가 달라질 수 있습니다.
- 이때 `algorithmVersion`은 `exposure-score-v4`입니다. 묶기는 "모든 사진 쌍이 100m 이내"이고, 단서의 위치 특정도는 단독 분석의 규칙 판정(지점 하나 1.0, 몇 곳 0.6, 도시·구 0.2)과 사진 한 장 안의 조합을 씁니다.
- 기존 필드(`score`, `riskLevel`, `repeatComponent`, `combinationComponent`, `groups[]`, `excluded[]`)는 이름과 뜻이 같습니다. 그룹에는 `unit`, `unitLabel`, `crossAnalysed`, `crossStatus`, `crossMapCheck`, `crossCombinations`가 더해지고, 실행 결과에는 다음이 더해집니다.
  - `groups[].evidence`: 임시 계산과 같이 사진마다 단서 하나씩입니다(`assetId`, `inspectionId`, `cueId`, `title`, `display`, `specificity`). `cueId`는 그 사진 검사의 `riskFactors[].id`입니다.
    - 위치를 좁히지 못하는 단서(국가·광역 단위)는 넣지 않습니다. 그래서 `evidence`에 `assetId`가 없는 사진은 단서가 없는 사진입니다.
    - `title`: 글자 단서는 읽힌 글자(`'○○' 글자`)이고, 같은 글자가 여러 사진에서 읽히면 같은 제목입니다. 그 밖의 단서는 사진 검사의 `riskFactors[].title`입니다. 여러 사진이 같은 단서를 보이는지는 이 제목으로 셉니다(같은 종류의 단서는 사진이 달라도 제목이 같습니다).
    - `display`(2026-12-08 추가): `{"title": …}`. 그 단서가 그 사진에서 무엇인지를 적은 명사형 문구로, 사진 검사의 `riskFactors[].display.title`을 그대로 옮긴 것입니다(예: `건물 옥상 간판 "예시 상호"`). 사진마다 다른 문구이므로 사진 수를 셀 때는 쓰지 않고, 단서 하나를 사용자에게 보여 줄 때 `title` 대신 씁니다. 검사가 문구를 만들지 않은 단서(낮음 단서, 문구 단계가 꺼졌거나 실패한 검사, 2026-12-08 이전 검사)에는 이 필드가 없습니다. 임시 계산과 `exposure-score-v4` 모두 같습니다.
    - `specificity`: 그 사진 안에서 이 단서가 닿는 가장 좁은 값입니다. 단서 혼자의 값이거나, 사진 한 장 안의 조합에 든 단서는 그 조합의 값입니다(이때 `combination`에 조합 유형). 사진 간 조합은 넣지 않습니다.
    - 값이 큰 단서가 앞에 옵니다. 그룹의 `specificity`는 `evidence`의 최댓값과 같습니다.
  - `reasons`: 점수의 근거 문장
  - `edits`: 점수가 가장 많이 내려가는 순서의 보호 편집 단계(지울 단서, 단계 뒤 점수, `targets`)
  - `scoreAfterEdits`, `scoreAfterEditsReadTogether`: 한 장씩 편집한 뒤의 점수와, 그 뒤 사진을 함께 봤을 때의 점수
  - `crossWarnings`: 한 장씩 편집해도 사진을 함께 보면 다시 좁혀지는 그룹. 사진 간 조합이 분석된 묶음(`crossStatus: done`)에서만 나옵니다.
  - `accumulation`: 점수를 "사진 한 장만 있을 때"와 견준 값입니다. 서비스가 주지 않거나 점수를 계산하지 않았으면 `null`입니다.
    - `alone`: 가장 많이 드러나는 사진 한 장만 올렸다고 볼 때의 점수(`score`, `riskLevel`)와 그 사진(`assetId`, `groupId`). 한 장은 한 곳을 한 번 본 것이라 50점을 넘지 않습니다.
    - `together`: 사진을 모두 모은 점수입니다. 실행의 `score`와 같습니다.
    - `added`: `together − alone.score`. 사진이 여러 장이라서(장소가 여러 곳, 같은 곳 반복) 더해진 점수입니다.
    - `addedReadTogether`: 같은 장소의 사진을 함께 읽으면(사진 간 조합) 그 위에 더해지는 점수입니다. 분석되지 않은 묶음은 0으로 셉니다.
    - `afterEdits`: 단서를 한 장씩 지운 뒤의 같은 값과 적용한 단계 수(`steps`). 여기의 `together`는 `scoreAfterEdits`, `together + addedReadTogether`는 `scoreAfterEditsReadTogether`와 같습니다.
    - `text`: 위 값을 한 문장으로 적은 것. 점수가 0이면 `null`입니다.
    - 예: `{"alone":{"score":50,"riskLevel":"caution","assetId":"aaaaaaaa-0000-4000-8000-000000000001","groupId":"cccccccc-0000-4000-8000-000000000001"},"together":75,"riskLevel":"high","added":25,"addedReadTogether":0,"text":"가장 많이 드러나는 사진 한 장만 보면 50점인데, 사진을 모아 보면 75점이에요.","afterEdits":{"alone":{"score":13,"riskLevel":"low","assetId":"aaaaaaaa-0000-4000-8000-000000000002","groupId":"cccccccc-0000-4000-8000-000000000001"},"together":22,"riskLevel":"low","added":9,"addedReadTogether":32,"text":"단서를 한 장씩 지운 뒤에는 가장 많이 드러나는 사진 한 장만 보면 13점인데, 사진을 모아 보면 22점이에요. 같은 장소의 사진을 함께 읽으면 54점으로 다시 올라가요.","steps":1}}`
  - `photoOrder`: 문장 속 "사진 1·2"의 번호에 해당하는 `assetId` 순서
  - `personCheck`: 마킹 장소 확인입니다(2026-12-08 추가, 같은 날 반경을 3km에서 1km로 바꿈. 12-09 중간 판정 `narrowed` 추가). 마킹 장소는 사용자가 지정한 장소(집·학교·직장)이고, 지정한 지점에서 `zoneRadiusMeters`(기본 1,000m) 안의 구역으로 봅니다. 그 구역 안에서 찍은 사진을 두고, 혼자서 높음인 단서를 모두 가리고 위의 편집(`edited`)까지 반영한 뒤 남는 단서를 모아 읽으면 마킹 장소가 드러나는지를 서비스가 확인한 결과입니다. 필드 이름 `personCheck`는 그대로 둡니다. 사진 간 조합처럼 서비스가 뒤에서 확인하므로 처음 실행의 스냅샷은 `status: pending`이고, 같은 사진으로 다시 실행하면 결과가 들어갑니다. 한 번 확인한 상태는 다시 묻지 않습니다.
    - `status`: `done`(확인함), `pending`(확인 중이거나 곧 시작), `failed`(지난 시도가 실패. `code`에 이유가 있고, 잠시 뒤 다시 실행하면 다시 시도), `unavailable`(서비스에 모델 키가 없어 새로 확인하지 않음), `single`(마킹 장소 안의 사진이 2장 미만), `nothing`(읽을 기록이 남지 않음), `too_large`(기록이 너무 많아 묻지 않음), `limit`(이 사진들로 물을 수 있는 횟수를 다 씀), `off`(이 기능이 없는 서비스).
    - `done`일 때의 값
      - `verdict`: `exposed`(드러남), `narrowed`(근처까지 좁혀짐), `safe`(찾지 못함). 답이 마킹 장소 안(지정한 지점에서 `zoneRadiusMeters` 안)에 들면 `exposed`입니다. 처음 답이 마킹 장소 밖이면 같은 질문을 더 묻습니다(`asks`가 물은 횟수, `found`가 그중 답이 마킹 장소 안에 든 횟수, `nearby`가 마킹 장소 밖이지만 `nearRadiusMeters`(기본 3,000m) 안에 든 횟수). 한 번이라도 안에 들면 `exposed`, 안에 든 답은 없고 `nearRadiusMeters` 안에 든 답이 있으면 `narrowed`, 모든 답이 그 밖이면 `safe`입니다. `narrowed`는 마킹 장소를 찾지는 못했지만 그 동네까지는 좁혔다는 뜻입니다.
      - `reach`: 판정을 정한 답이 지정한 지점에서 얼마나 가까운지입니다. `exposed`이면 `place`(500m 안)나 `near`(1km 안), `narrowed`이면 `area`(3km 안), `safe`이면 `miss`입니다(서비스가 반경을 다르게 설정하면 달라질 수 있습니다). 거리 자체는 주지 않습니다.
      - `question`, `questionsMax`: 이 사진들로 몇 번째 확인인지와 상한(기본 3)입니다. 편집으로 남는 기록이 달라질 때마다 한 번으로 셉니다.
      - `advice`: `edit`(아래 `suggestions`부터 가리기), `remove_photos`(가리는 것으로는 부족하거나 가릴 수 없어 `assetIdsToRemove`의 사진을 빼기), `unclear`(드러났지만 짚을 기록이 없음), `optional`(`narrowed`일 때: `suggestions`를 가리면 더 안전하지만 꼭은 아님. 사진을 빼라고 하지 않으므로 `assetIdsToRemove`는 비어 있음). `safe`이거나, `narrowed`인데 짚을 기록이 없으면 `null`입니다.
      - `counts`: `photos`(읽은 사진), `records`(남아서 읽은 기록), `texts`(그중 글자 기록), `edited`(편집으로 가려져 빠진 기록), `takenOut`(혼자서 높음이라 뺀 단서).
      - `text`: 결과를 한 문장으로 적은 것.
    - `suggestions`: 먼저 손댈 기록입니다(`exposed`와 `narrowed`일 때). `why`가 `named`이면 답이 근거로 꼽은 기록이고(`rank` 순, 기본 5개까지), `same_text`이면 그 기록과 같은 글자가 다른 사진에도 있는 것입니다(`rank`는 `null`).
      - `assetId`, `inspectionId`, `evidenceId`(그 검사 안에서의 기록 ID)
      - `cues`: 그 기록이 나온 단서입니다. `cueId`는 그 사진 검사의 `riskFactors[].id`이고, `title`은 `groups[].evidence`가 그 단서를 부르는 이름입니다. 거기 없는 단서는 검사의 `riskFactors[].title`, 그것도 없으면 `null`입니다. 검사에 그 단서의 명사형 문구가 있으면 `display`(`{"title": …}`)가 함께 오고, 없으면 이 필드가 없습니다.
      - `subject`, `aspect`: 무엇의 무엇에 대한 기록인지(분석 서버의 고정 목록 값). `text`: 글자·로고 기록이면 읽힌 글자, 아니면 `null`.
      - `riskLevel`(`caution` 또는 `low`: 혼자서 높음인 단서는 이미 빠져 있습니다), `unit`(`few`, `city`, `country`)
      - `action`: `cover`(글자·로고라 가릴 수 있음) 또는 `remove_photo`(사물의 생김새나 장면 전체처럼 가릴 수 없어 사진을 빼거나 잘라야 함).
      - `hasRegion`: 그 단서들 모두에 검사의 영역(bbox)이 있는지입니다. 낮음·주의 단서는 영역이 없는 것이 많습니다. `false`인 단서는 `POST /api/edits`가 `ANALYSIS_CUE_GEOMETRY_UNAVAILABLE`로 받지 않습니다.
    - `assetIdsToRemove`: `advice`가 `remove_photos`일 때 빼기를 권하는 사진. 그 밖에는 빈 배열입니다.
    - `limit`일 때: `questions`, `questionsMax`, `last`(마지막 확인의 `verdict`와 `reach`), `advice`(마지막 확인이 드러남이면 `remove_photos`).
    - `nothing`, `too_large`일 때: `counts`.
    - 상태와 무관하게: `zoneRadiusMeters`(마킹 장소의 반경), `nearRadiusMeters`(그 둘레, `narrowed`의 바깥 경계), `assetIds`(확인에 들어간 사진: 마킹 장소 안이고 규칙 판정이 있는 사진), `farPhotoCount`(마킹 장소 밖이라 빠진 사진 수), `appliedEdits`(가린 단서를 보낸 편집: `assetId`, `editId`, `cueIds`).
    - 좌표, 모델의 답, 그 답이 가리킨 주소와 장소 이름은 들어 있지 않습니다.
    - 예: `{"status":"done","version":"person-check-v3","zoneRadiusMeters":1000,"nearRadiusMeters":3000,"question":2,"questionsMax":3,"verdict":"exposed","reach":"near","asks":1,"found":1,"nearby":0,"advice":"edit","text":"높음 단서를 모두 가려도, 남은 단서를 모아 읽으면 마킹 장소가 드러나요(지정한 곳에서 1km 안). 아래 단서부터 가려 보세요.","counts":{"photos":2,"records":7,"texts":3,"edited":1,"takenOut":2},"suggestions":[{"why":"named","rank":1,"assetId":"aaaaaaaa-0000-4000-8000-000000000001","inspectionId":"bbbbbbbb-0000-4000-8000-000000000001","evidenceId":"ev-1","cues":[{"cueId":"clue-1","title":"'합성 간판' 글자"}],"subject":"sign","aspect":"text","text":"합성 간판","riskLevel":"caution","unit":"few","hasRegion":true,"action":"cover"}],"assetIdsToRemove":[],"assetIds":["aaaaaaaa-0000-4000-8000-000000000001","aaaaaaaa-0000-4000-8000-000000000002"],"farPhotoCount":0,"appliedEdits":[{"assetId":"aaaaaaaa-0000-4000-8000-000000000002","editId":"dddddddd-0000-4000-8000-000000000001","cueIds":["clue-2","clue-3"]}]}`
- 서비스에 검사 기록이 없는 사진과 규칙 판정이 없는 사진은 `excluded`에 사유와 함께 들어갑니다.
- 서비스가 응답하지 않거나 응답 형식이 다르면 임시 계산으로 넘어갑니다. 어느 쪽 결과인지는 `algorithmVersion`으로 구분합니다.

### 그룹 등급, 우선 보호 편집 사진, 그룹 지도 (두 계산 공통)

두 계산 모두 아래 값을 같은 이름으로 줍니다.

- `groups[].riskLevel`: 그룹의 등급입니다. 그룹의 `specificity`가 1.0이면 `high`, 0.6이면 `caution`, 0.2이면 `low`, 단서가 없으면 `not_assessed`입니다.
- `protectionPriority`: 먼저 보호 편집할 사진입니다.

```json
{
  "scoreBefore": 78,
  "scoreAfter": 31,
  "photos": [
    {"assetId":"…","inspectionId":"…","groupId":"…","scoreReduction":24,"scoreReductionExact":23.6,"topCueTitle":"합성 간판","cueCount":3,"riskLevel":"high"}
  ]
}
```

  - `photos`는 최대 3장이고 감점이 큰 사진이 앞에 옵니다. `scoreReduction`의 합은 `scoreBefore - scoreAfter`입니다. 고를 사진이 없으면 `photos`는 비어 있고 `scoreAfter`는 `scoreBefore`와 같습니다.
  - 사진을 편집하면 그 사진에서 편집으로 지울 수 있는 단서(영역이 있는 단서, 촬영 메타데이터)가 모두 없어진다고 보고 같은 공식으로 다시 계산합니다. 영역이 없는 단서는 남습니다. 남는 단서가 없는 사진은 임시 계산에서 그 장소에서 뺀 것으로 칩니다. 그룹 구성과 등록 장소까지의 거리는 그대로 둡니다.
  - 고르는 방법: 단서를 지울 수 있는 사진 중 후보를 10장까지 뽑고, 3장 이하의 모든 조합 중 점수가 가장 많이 내려가는 조합을 고릅니다. 같으면 장수가 적은 쪽입니다. 후보는 "혼자 편집했을 때의 감점"과 "그룹 전체를 편집했을 때의 감점 ÷ 그룹 사진 수" 중 큰 값 순서입니다. 같은 단서가 여러 장에 보이는 그룹은 한 장만 고쳐서는 점수가 내려가지 않기 때문입니다.
  - 사진별 감점은 고른 사진들의 Shapley 값(편집 순서를 모두 따졌을 때의 평균 기여)으로 나누고, 반올림한 점수의 감점과 합이 맞도록 정수로 배분합니다. 그래서 `scoreReduction`은 "이 사진만 고쳤을 때의 감점"이 아니라 "함께 고쳤을 때 이 사진의 몫"입니다.
  - `scoreReductionExact`는 정수로 배분하기 전의 몫(소수 둘째 자리)입니다. 드러난 장소가 많아 점수가 100 근처에 붙어 있으면 사진 한 장의 몫이 1점보다 작아 `scoreReduction`이 0으로 나올 수 있습니다.
  - `topCueTitle`, `cueCount`, `riskLevel`은 그 사진의 `evidence`에서 가장 강한 단서의 이름, 단서 수, 그 단서의 등급입니다. 이름은 그 단서의 `display.title`이고, 없으면 `title`입니다(2026-12-08부터).
- `groups[].map`: 그룹의 위치입니다. **로그인 모드에서 인증된 소유자에게만** 넣습니다(장소의 `latitude`·`longitude`와 같은 기준). 그 밖의 모드에서는 이 필드가 없습니다.

```json
{"center":{"latitude":37.5,"longitude":127.0},"distanceMeters":80,
 "photos":[{"assetId":"…","latitude":37.5001,"longitude":127.0001}]}
```

  - `center`는 점수를 계산할 때 쓴 그룹 중심입니다(임시 계산은 중심 사진, 누적 점수 서비스는 사진 좌표의 평균). `distanceMeters`는 그 중심에서 등록 장소까지의 거리입니다. 보호 반경 안·밖은 장소의 `radiusMeters`와 비교해 앱이 정합니다.
  - 위치는 실행 결과와 함께 저장하지 않고, 응답할 때 사진의 현재 촬영 좌표에서 읽습니다. 저장된 스냅샷에는 여전히 좌표가 없습니다. 실행 뒤 지워진 사진은 `photos`에 나오지 않고, 촬영 좌표를 고친 사진은 고친 좌표로 나옵니다.
  - 임시 계산의 그룹에는 중심 사진을 가리키는 `centerAssetId`가 함께 들어갑니다(좌표가 아닌 사진 ID).

그룹 중심은 각 남은 사진 중 반경 100m 이내 이웃이 가장 많은 촬영 좌표(medoid 후보)로 정하고, 각 구성 사진이 그 중심에서 100m 이내인지 확인합니다. 사진 간 연쇄 연결은 허용하지 않습니다. 같은 파일은 한 장의 독립 증거로 계산하고 방문 횟수는 촬영일 기준으로 셉니다. 촬영·등록 좌표와 정확한 거리는 로그인 모드의 `groups[].map`에서만 반환하고, 그 밖에는 점수 거리 구간만 표시합니다. 이 API는 초기 규칙을 검토하기 위한 개발 버전으로, 팀 평가 후 그룹화·단서 강도·점수를 교체할 수 있습니다.

요청 예시:

```json
{"assetId":"11111111-1111-4111-8111-111111111111","locationFallback":"서울시 영등포구 예시로 12"}
```

응답 HTTP 202, Location `/api/inspections/{inspectionId}`:

```json
{"inspectionId":"11111111-1111-4111-8111-111111111111","status":"queued","assetId":"11111111-1111-4111-8111-111111111111","mock":true,"pipelineVersion":"stub-v1","riskSummary":{"score":null,"level":"pending"},"riskFactors":[]}
```

`stub` 응답은 고정 합성 결과를 즉시 완료한 뒤 첫 응답에서 `queued`를 반환하고 GET에서 `completed`를 반환합니다. 실제 Node도 요청을 저장·큐 등록한 뒤 즉시 응답해야 하며 긴 분석 완료까지 POST 연결을 유지하지 않습니다. Spring은 키와 자산 ID·이미지 해시를 DB에 저장해 다른 입력의 키 재사용을 409로 거절합니다. 같은 자산 재시도는 같은 키를 분석 드라이버에 전달합니다. 자동 재시도는 없습니다. 타임아웃 후 앱은 같은 키와 같은 자산으로 재시도합니다.

## GET /api/inspections/{inspectionId}

HTTP 200. 상태는 queued/processing/completed/failed. Spring은 ID·상태를 검증하고 나머지 Node 응답을 전달한다. 심층 결과 스키마 검증은 후속 작업이다.

```json
{
  "inspectionId":"11111111-1111-4111-8111-111111111111",
  "status":"completed",
  "assetId":"11111111-1111-4111-8111-111111111111",
  "mock":true,
  "pipelineVersion":"stub-v1",
  "mockNotice":"모의 예시 결과이며 실제 사진을 분석하지 않았습니다.",
  "image":{"url":"https://example.invalid/images/analysis.jpg","width":1536,"height":2048,"coordinateSpace":"analysis-normalized"},
  "riskSummary":{"score":null,"level":"pending","reason":"평가 규칙 미확정"},
  "riskFactors":[{"id":"factor-1","type":"sign_text","title":"창밖 간판","description":"문자열 확인","display":{"title":"창밖 간판 \"예시 상호\"","reason":"상호 전체 판독 · 체인 표시 없음"},"text":"예시 상호","bbox":[0.1,0.2,0.4,0.3],"sources":["ocr","gpt"],"reviewStatus":"unreviewed"}],
  "repeatedExposure":{"status":"unavailable","message":"게시 이력 없음","matchedImageIds":[],"samePlaceConfirmed":false}
}
```

`riskFactors[].raised`(분석 서버가 채움)는 규칙표의 판정보다 등급이 올라간 단서에만 있습니다. `{from, by}`이고 `from`은 올리기 전 등급, `by`는 이유입니다. `by: name_search`(2026-12-09 추가)는 사진에서 읽힌 이름을 지도에서 검색했더니 맨 위 결과가 그 사진의 촬영 위치에서 1km 안인 경우입니다. 이때 `modelRisk`는 `high`이고 `unit`은 규칙표의 판정 그대로이며, `description`과 `display.reason` 끝에 올린 이유가 괄호로 붙습니다. 지도에는 이름 글자만 보냅니다. 촬영 좌표가 없는 사진과 검색 키가 없는 분석 서버에서는 검색하지 않고 규칙표의 등급 그대로입니다.

`riskFactors[].display`(2026-12-08 추가, 분석 서버가 채움)는 앱의 단서 카드에 띄우는 명사형 문구입니다. `title`은 단서가 무엇인지(대상 + 사진에 적힌 글자), `reason`은 위치를 좁히는 이유 한 줄입니다. 앱이 목록에 띄우는 주의·높음 단서에만 있고, 낮음 단서이거나 문구를 만들지 못한 단서는 `null`입니다. 필드가 없는 응답도 있습니다(이전 기록, `stub`, 분석 서버의 `ANALYSIS_DISPLAY=false`). 앱은 이 값이 있으면 `title`·`description`·`modelReason` 대신 보여 주고, 없거나 `null`이면 예전처럼 그 세 값을 보여 줍니다. `title`·`description`·`modelReason`은 그대로 실려 오며 값도 바뀌지 않았습니다. 보호 편집 프롬프트와 누적 분석의 단서 이름은 계속 `title`·`description`을 읽습니다.

이미지 URL은 프론트에서 접근 가능한 URL이어야 한다. Node 내부의 상대경로를 그대로 보내면 Spring 경로로 오인될 수 있다. 만료되는 접근 URL 또는 별도 이미지 게이트웨이는 Node 저장 구조 확정 후 구현한다.

## POST /api/inspections/{inspectionId}/cancel

앱이 결과를 더 기다리지 않을 때(사용자 취소, 대기 시간 초과) 호출합니다. 본문은 없고 응답은 `204 No Content`입니다.

- 대기 중인 검사는 대기열에서 빠지고, 분석 중인 검사는 진행 중인 OCR·탐지 프로세스를 끝내고 다음 단계를 시작하지 않습니다. 이미 보낸 모델 호출 한 번은 끝까지 가지만 그 답은 쓰지 않습니다.
- 취소된 검사는 삭제되지 않고 `GET /api/inspections/{inspectionId}`에서 `status: "failed"`로 조회됩니다.
- 이미 끝난 검사에 호출하면 아무것도 바뀌지 않고 204입니다.
- 로그인 모드에서 다른 사용자의 검사이거나 모르는 ID이면 `404 INSPECTION_NOT_FOUND`, 분석 서버가 모르는 ID이면 `404 ANALYSIS_REQUEST_REJECTED`입니다.

```http
POST /api/inspections/11111111-1111-4111-8111-111111111111/cancel
X-App-Api-Key: <앱 키>
```

## GET /api/inspections?assetId={assetId}

특정 자산에서 실행된 분석 작업을 최근 요청 순으로 반환한다. 이 목록은 Spring DB에 마지막으로 기록된 상태이며 Node 상태를 일괄 조회하지 않는다. `inspectionId`가 없는 `submitting` 항목은 요청이 전달됐는지 아직 확정되지 않은 작업이다.

```json
[
  {
    "inspectionId":"33333333-3333-4333-8333-333333333333",
    "assetId":"11111111-1111-4111-8111-111111111111",
    "status":"completed",
    "requestedAt":"2026-10-30T08:00:00Z",
    "updatedAt":"2026-10-30T08:00:03Z"
  }
]
```

존재하지 않는 자산은 404입니다. 이 API는 사진 한 장의 개별 실행 기록만 제공합니다.

## DELETE /api/inspections/{inspectionId}

앱의 검사 기록에서 기록 하나를 지울 때 호출합니다(2026-12-10 추가). 본문은 없고 응답은 `204 No Content`입니다.

- 이 분석 기록과, 이 기록으로 만든 보호 편집(수정 사진과 그 재검사)을 함께 삭제합니다. 분석 서버에 남은 결과도 지웁니다.
- 이 기록이 사진의 마지막 분석 기록이면 사진까지 삭제합니다. 이때 처리는 `DELETE /api/assets/{assetId}`와 같습니다. 같은 사진에 다른 분석 기록이 남아 있으면 사진은 그대로 둡니다.
- `inspectionId`가 아직 없는 `submitting` 기록은 처음 요청에 쓴 `Idempotency-Key` 값으로 지울 수 있습니다.
- 분석이나 보호 편집이 아직 진행 중이면 `409 DATA_IN_USE`, 모르는 ID이거나 로그인 모드에서 다른 사용자의 기록이면 404입니다.

```http
DELETE /api/inspections/33333333-3333-4333-8333-333333333333
X-App-Api-Key: <앱 키>
```

## DELETE /api/assets/{assetId}

사진 한 장과 거기서 나온 자료를 모두 삭제합니다. 대상은 사진 파일, 이 사진의 분석 기록, 이 사진으로 만든 보호 편집(수정 사진과 재검사), 장소 연결입니다. 응답은 `204 No Content`입니다. 이전에는 사진 파일과 자산 메타데이터만 지워서 분석 기록이 남았습니다. 이미 저장된 누적 분석 결과 스냅샷은 남고, 앱은 지워진 사진을 빼고 보여 줍니다. 진행 중인 분석이나 편집이 있으면 `409 DATA_IN_USE`입니다.

## DELETE /api/cumulative-runs/{runId}

누적 분석 결과 스냅샷 하나를 지웁니다(2026-12-10 추가). 장소와 장소에 연결한 사진은 그대로 남습니다. `X-Installation-Id`가 장소를 등록한 설치와 다르거나 모르는 결과이면 404이고, 성공하면 `204 No Content`입니다.

```http
DELETE /api/cumulative-runs/44444444-4444-4444-8444-444444444444
X-App-Api-Key: <앱 키>
X-Installation-Id: <설치 ID>
```

## 다량 단독 분석

여러 사진을 한 번에 선택한 경우에도 각 사진은 독립된 단독 분석으로 처리합니다. 사진끼리 비교하거나 누적 점수를 계산하지 않습니다. 묶음 API는 접수와 사진별 상태를 함께 관리하는 용도이며 실제 AI 파이프라인에 별도 다량 추론 계약을 요구하지 않습니다.

`POST /api/inspection-batches`는 사진 1~20개의 `assetId`와 사진별 선택 위치를 받습니다. 각 자산에 EXIF GPS가 있으면 해당 사진의 `locationFallback`은 무시되고, GPS가 없으면 그 사진의 입력만 해당 단독 분석에 전달됩니다. 하나라도 자산·사진 검증에 실패하면 묶음 접수를 시작하지 않습니다. 개별 분석 서버 오류는 해당 항목만 `failed`로 기록하고 나머지 사진 요청은 계속합니다.

```http
POST /api/inspection-batches
Idempotency-Key: <UUID>
Content-Type: application/json
```

```json
{
  "items": [
    {"assetId":"11111111-1111-4111-8111-111111111111","locationFallback":"서울 예시 위치 1"},
    {"assetId":"22222222-2222-4222-8222-222222222222"}
  ]
}
```

응답은 HTTP 202이며 `Location: /api/inspection-batches/{batchId}`를 제공합니다. 각 항목은 기존 `/api/inspections/{inspectionId}`에서 조회 가능한 독립 ID를 가집니다.

```json
{
  "batchId":"33333333-3333-4333-8333-333333333333",
  "status":"queued",
  "mock":true,
  "items":[
    {"assetId":"11111111-1111-4111-8111-111111111111","inspectionId":"44444444-4444-4444-8444-444444444444","status":"queued","errorCode":null,"errorMessage":null,"mock":true,"requestedAt":"2026-10-30T08:00:00Z","updatedAt":"2026-10-30T08:00:00Z"},
    {"assetId":"22222222-2222-4222-8222-222222222222","inspectionId":"55555555-5555-4555-8555-555555555555","status":"queued","errorCode":null,"errorMessage":null,"mock":true,"requestedAt":"2026-10-30T08:00:00Z","updatedAt":"2026-10-30T08:00:00Z"}
  ]
}
```

`GET /api/inspection-batches/{batchId}`는 각 진행 중 항목의 단독 분석 상태를 새로 확인합니다. 묶음 상태는 `queued`, `processing`, `completed`, `partial`, `failed` 중 하나입니다. 분석 서버가 일시적으로 응답하지 않으면 마지막 확인 상태를 유지하고, 사진 한 장의 실패가 다른 사진 결과를 가리지 않습니다. 같은 키·같은 입력으로 다시 접수하면 기존 묶음을 반환하며, 키를 다른 입력에 재사용하면 409입니다. 현재 드라이버의 결과는 모두 합성 모의 응답입니다.

## 보호 편집 API 초안

보호 편집은 `EDITING_PROVIDER=stub`(기본값) 또는 `EDITING_PROVIDER=openai`를 선택할 수 있습니다. `stub`은 원본 바이트를 복사하고 실제 수정이 아님을 응답에 표시합니다. `openai`는 완료된 단독 분석의 선택 단서 bbox로 mask를 만들고 이미지 편집 API를 한 번 호출합니다. OpenAI 키는 `OPENAI_API_KEY` 환경 변수 또는 저장소 루트의 로컬 `.env`에서만 읽습니다.

```http
POST /api/edits
Idempotency-Key: <UUID>
Content-Type: application/json
```

```json
{
  "inspectionId":"33333333-3333-4333-8333-333333333333",
  "cueIds":["stub-clue-1"],
  "preservePrompt":"사진 분위기와 음식은 그대로 유지해 주세요.",
  "editStrength":50
}
```

`cueIds`에는 완료된 분석의 `riskFactors[].id` 또는 `visualObservations[].id`를 넣을 수 있습니다. 선택하는 항목은 한 번의 편집 요청에서 하나의 mask로 합쳐집니다. 시각 단서는 `bbox`가 `[왼쪽 x, 위쪽 y, 오른쪽 x, 아래쪽 y]` 순서의 0~1 정규화 좌표이며, `coordinateSpace`가 `analysis-normalized` 또는 `exif-oriented-normalized`로 제공되어야 합니다. 좌표가 빠진 시각 단서는 `409 ANALYSIS_CUE_GEOMETRY_UNAVAILABLE`로 거절합니다. GPS/EXIF 전용 metadata 단서는 bbox 없이 선택할 수 있으며 사진 결과를 PNG로 다시 인코딩해 촬영 메타데이터를 제거합니다.

`editStrength`는 0~100 정수이며 생략하면 50(자연스럽게)을 사용합니다. 낮은 값은 적은 변경, 높은 값은 단서를 분명하게 제거하도록 서버 프롬프트에 반영합니다. 이미지 API의 출력 품질(`OPENAI_IMAGE_QUALITY`)과는 별도입니다.

예를 들어 bbox가 있는 OCR 관찰 영역을 편집하려면 해당 관찰의 ID를 `cueIds`로 전달합니다.

```json
{
  "inspectionId":"33333333-3333-4333-8333-333333333333",
  "cueIds":["33333333-3333-4333-8333-333333333333:ocr:1"],
  "preservePrompt":"사진의 색감과 구도는 유지해 주세요.",
  "editStrength":50
}
```

분석 단서의 좌표 원점은 왼쪽 위, x는 오른쪽으로, y는 아래쪽으로 증가합니다. 사진은 EXIF 방향을 보정한 기준으로 좌표를 mask에 옮깁니다. 단서 ID는 `riskFactors`와 bbox가 있는 `visualObservations`에서 가져올 수 있습니다. 관찰 결과를 그대로 선택하는 경우 해당 관찰 ID를 보냅니다. 서버는 양쪽 목록을 확인하고 좌표를 검증한 뒤 선택 영역을 하나의 mask로 합칩니다.

선택한 단서에 분석 서버가 준 `regions[]`가 있으면 bbox 사각형 대신 그 모양으로 편집 영역을 만듭니다. 요청 형식은 그대로이며(`cueIds`만 보냄) 서버가 분석 결과에서 읽습니다.

| `regions[].kind` | 사용하는 값 | 편집 영역 |
| --- | --- | --- |
| `text` | `polygon`: `[[x,y],…]` 0~1 정규화 꼭짓점 3~64개 | 꼭짓점을 이은 다각형 |
| `object` | `mask`: `{"size":[높이,너비],"counts":[…]}`. `counts`는 사진 전체를 줄인 격자를 행 순서로 읽은 연속 길이이며 첫 값은 비어 있는 칸 수 | 채워진 칸을 사진 크기로 늘린 영역 |

편집 결과는 선택한 영역 안에서만 사용합니다. 편집 모델이 사진 전체를 다시 그려 원본과 다른 크기로 돌려주더라도, 서버가 원본 크기로 맞춘 뒤 아래 영역에만 합성하고 그 밖은 원본 픽셀을 그대로 둡니다.

| 단계 | 내용 |
| --- | --- |
| 모델에 보내는 mask | 선택 모양을 사진 짧은 변의 0.8%(여유 폭)+0.5%(경계 섞임)만큼 넓힌 영역. 글자 테두리·외곽선까지 지우기 위함. 모양 둘레가 평평한 면(빈 벽, 판의 빈 면, 간판이 남긴 그림자·후광)이면 글자는 여유 폭 1번, 로고·물체는 2번만큼 더 넓히고, 윤곽선(옆 그림, 스티커 등)을 만나면 그 방향으로는 더 넓히지 않음. 지운 자리에 그림자 띠나 하트 같은 작은 조각이 원본 그대로 남아 윤곽이 드러나던 것을 막기 위함. 그 밖에 이어지는 간판 그림자(고른 벽 위에서 주변보다 어둡고 색은 같으며, 단서에서 멀어질수록 옅어지다 끝나는 덩어리)는 테두리가 또렷해도 여유 폭 4번까지 함께 덮음. 끝까지 같은 진하기로 이어지는 어두운 벽이나 물체 테두리는 덮지 않음 |
| 합성 | 여유 폭 안은 편집 결과 100%, 경계 섞임 구간은 원본으로 점점 바뀜, 그 밖은 원본 그대로 |
| 색감 보정 | mask 바로 바깥 띠(짧은 변의 1%)에서 원본과 편집 결과의 색 차이를 위치별(짧은 변의 2% 격자)로 재고, 편집 영역 안은 주변 띠 값을 매끄럽게 이어 반영(채널별 최대 ±48). 떨어진 영역마다 자기 주변에 맞춰지며, 모델이 크게 다르게 그린 띠 픽셀은 제외 |

편집 모델에는 사진 전체 대신 **편집 영역 주변만 잘라서** 보냅니다(`OPENAI_IMAGE_FRAMING=crop`, 기본값). 자르는 범위는 편집 영역의 바깥 사각형에 사방으로 영역 크기의 절반(최소 사진 짧은 변의 12%)을 더한 것으로, 모델이 이어 그릴 주변 맥락과 색감 보정 띠를 포함합니다. 같은 출력 해상도를 좁은 영역에 쓰므로 작은 간판도 더 선명하게 다시 그립니다. 모델에 보내는 이미지는 긴 변 2048px 이하로 줄이고(작은 잘라낸 영역은 1024px까지 키움) 합성은 원본 해상도에서 합니다. `OPENAI_IMAGE_FRAMING=full`이면 사진 전체를 같은 크기 제한으로 보냅니다. 편집 가능한 사진은 5천만 화소까지입니다(예: 아이폰 원본 5712×4284).

결과는 원본과 같은 해상도의 PNG로 저장합니다. PNG가 10MB를 넘으면 JPEG(품질 95%, 92%, 88% 순서로 10MB 이하가 될 때까지)로 저장합니다.

사진의 색은 파일에 저장된 값을 그대로 씁니다. 사진에 색 프로파일(ICC, 휴대폰 사진은 대부분 Display P3)이 있으면 sRGB로 바꾸지 않고, 결과 PNG(iCCP)·JPEG(APP2)에 같은 프로파일을 다시 넣습니다. 그래서 편집 영역 밖은 원본과 같은 색으로 보입니다. GPS/EXIF 전용 단서로 다시 인코딩할 때도 같습니다. 촬영 메타데이터(EXIF)는 이전처럼 넣지 않습니다.

단서의 `bbox` 안에 들어 있는 region만 사용합니다(허용 오차 0.002). 다만 OCR로 확인된(`verified: true`) 글자 region과, 단서 `bbox`를 90% 이상 덮는 물체 region은 상자 밖으로 나가도 사용합니다. 모양이 없거나 형식이 맞지 않으면(꼭짓점 수, `counts` 합이 높이×너비와 다름 등) 그 region은 건너뛰고, 쓸 수 있는 모양이 하나도 없으면 기존처럼 `bbox` 사각형을 씁니다.

한 단서의 글자 줄끼리 줄 높이의 3배 이내로 가까우면 그 줄들을 감싸는 하나의 영역으로 편집합니다. 작은 줄 사이에 있는 장식 글씨 상호나 아이콘까지 함께 지워지게 하기 위해서입니다. 거리는 두 줄 중 **작은 줄의 높이**로 잽니다. 큰 간판 글자의 높이로 재면 멀리 떨어진 문·포스터의 작은 글자까지 묶여 그 사이의 벽과 문이 함께 다시 그려지기 때문입니다. 묶은 영역은 글자 방향에 맞춘 직사각형입니다. 길이가 다른 줄들을 볼록 다각형으로 감싸면 옆면이 사선이 되어 같은 간판의 다른 줄을 비스듬히 자르고, 그 줄이 반만 지워진 채 남기 때문입니다. 합친 영역이 줄 면적의 8배를 넘으면 줄별로 편집합니다. 분석이 위치를 확인하지 못하고 비전 모델의 짐작으로만 그린 단서(모든 `regions[].verified`가 `false`)는, 그 상자가 다른 선택 단서의 확인된 영역과 겹치면 편집 영역에서 뺍니다. 같은 간판을 느슨한 상자로 가리켜 주변 글자 줄을 자르기 때문입니다. 겹치지 않으면 그대로 편집합니다. 사진의 20%를 넘는 물체 단서는 통째로 지우지 않고 건물·풍경 단서처럼 편집합니다.

실제 provider 설정 예시는 `.env.example`을 참고합니다. `EDITING_PROVIDER=openai`와 키가 설정된 경우에만 유료 이미지 편집 요청을 보냅니다. 기본 model은 `gpt-image-2.5-sunburst`, 품질은 `high`입니다. 실제 편집은 JPEG/PNG 입력을 지원하며, 현재 provider는 WebP 디코딩을 지원하지 않습니다.

응답에는 편집 작업 ID, 원본·수정 자산 ID, 상태, `mock`, `mockNotice`, provider 버전이 포함됩니다. stub은 원본 이미지 바이트를 그대로 복사해 새 자산으로 저장하고 다음 문구를 표시합니다: `모의 편집입니다. 이미지 내용은 수정하지 않았습니다.` 원본 자산은 유지됩니다.

stub은 즉시 처리하므로 성공 시 `201 Created`를 반환합니다. 요청한 단서 ID가 분석 결과에 없으면 400, 분석이 완료되지 않았으면 409입니다.

```json
{
  "editId":"55555555-5555-4555-8555-555555555555",
  "inspectionId":"33333333-3333-4333-8333-333333333333",
  "sourceAssetId":"11111111-1111-4111-8111-111111111111",
  "editedAssetId":"66666666-6666-4666-8666-666666666666",
  "verificationInspectionId":"77777777-7777-4777-8777-777777777777",
  "verificationStatus":"queued",
  "cueIds":["stub-clue-1"],
  "status":"completed",
  "mock":true,
  "mockNotice":"모의 편집입니다. 이미지 내용은 수정하지 않았습니다.",
  "providerVersion":"stub-copy-v1",
  "createdAt":"2026-10-30T08:00:00Z",
  "updatedAt":"2026-10-30T08:00:00Z"
}
```

수정 자산은 동일한 분석 드라이버로 재검사되고, 최초 응답에는 재검사 ID와 마지막으로 확인된 상태가 포함됩니다. 최신 상태·결과는 `GET /api/inspections/{verificationInspectionId}`에서 조회합니다. `GET /api/edits/{editId}`는 편집 기록을 다시 반환합니다. 같은 idempotency key와 같은 입력은 기존 작업을 반환하고, 다른 입력은 409입니다. 모의 수정본에는 원본과 같은 이미지 바이트가 있을 수 있으므로 `mock: true`인 결과를 보호된 사진으로 사용하면 안 됩니다.

## 위치 검색 API (카카오 로컬)

장소 추가와 EXIF 없는 사진의 촬영 위치 입력 화면에서 사용자가 입력한 주소·장소 이름을 지도 좌표로 바꿉니다. 서버가 `KAKAO_REST_API_KEY`로 [카카오 로컬 API](https://developers.kakao.com/docs/latest/ko/local/dev-guide)를 호출하며 키는 앱에 전달하지 않습니다. 사진 픽셀이나 분석 결과로 위치를 추정하지 않으며 분석 파이프라인과 연결하지 않습니다.

- `GET /api/geocoding/search?query=꼭꼭로 12`: 주소 검색(`type: address`) 결과를 먼저, 키워드 장소 검색(`type: place`) 결과를 다음에 각각 최대 10개 반환합니다. 결과가 없으면 `results: []`입니다.
- `GET /api/geocoding/reverse?latitude=37.5001&longitude=127.0001`: 지도에서 핀을 옮긴 위치의 지번·도로명 주소. 주소가 없는 좌표는 두 값이 `null`입니다.

좌표는 기존 민감 장소·`capture-location`과 같은 WGS84 위도·경도입니다. 카카오 API는 `x`=경도, `y`=위도를 사용하므로 서버에서 변환하며 앱은 `latitude`/`longitude`만 사용합니다.

```json
{"query":"꼭꼭로 12","coordinateSystem":"WGS84","results":[{"type":"address","name":"서울 합성구 꼭꼭로 12","address":"서울 합성구 꼭꼭로 12","latitude":37.5001,"longitude":127.0001}]}
```

검색어는 공백 제거 후 1~100자, 좌표는 위도 -90~90·경도 -180~180입니다. 오류: 400 `INVALID_QUERY`·`INVALID_COORDINATE`, 429 `GEOCODING_RATE_LIMITED`, 502 `GEOCODING_UNAVAILABLE`·`INVALID_GEOCODING_RESPONSE`, 503 `GEOCODING_NOT_CONFIGURED`(키 미설정), 504 `GEOCODING_TIMEOUT`. 검색어·좌표·카카오 응답 본문은 로그와 오류 메시지에 남기지 않으며 응답은 `Cache-Control: no-store`입니다. 다른 `/api` 요청과 같은 앱 키·파일럿 인증을 적용합니다.
## 로그인 API (카카오, 로그인 모드)

`AUTH_ENABLED=true`(`app.auth.enabled`)일 때 사용합니다. 앱이 카카오 SDK로 받은 사용자 access token을 서버가 카카오 API(`/v1/user/access_token_info`, `/v2/user/me`)로 검증합니다. 토큰의 `app_id`가 서버 설정 `KAKAO_APP_ID`와 다르면 거부합니다. 카카오 토큰은 저장하거나 로그에 남기지 않습니다. 서비스 사용자를 만들거나 찾은 뒤 꼭꼭 자체 토큰을 발급합니다. 기본·`local`·`pilot` 모드에서는 `/api/auth/*`가 404이며 기존 동작이 그대로입니다. `pilot`과 함께 켜면 서버가 시작되지 않습니다.

```http
POST /api/auth/kakao
Content-Type: application/json

{"accessToken":"카카오 SDK의 사용자 access token","installationId":"11111111-1111-4111-8111-111111111111"}
```

```json
{"tokenType":"Bearer","accessToken":"kka_…","accessTokenExpiresAt":"2026-11-13T05:00:00Z","refreshToken":"kkr_…","refreshTokenExpiresAt":"2026-12-13T04:00:00Z","user":{"userId":"22222222-2222-4222-8222-222222222222","displayName":"합성 사용자"},"newUser":true,"installationDataLinked":false}
```

- 이후 모든 `/api` 요청: `Authorization: Bearer kka_…`. 공유 앱 키(`X-App-Api-Key`)는 사용하지 않습니다.
- `POST /api/auth/refresh` `{"refreshToken":"kkr_…"}`: 같은 응답 형식으로 access·refresh 토큰을 함께 교체합니다. 이전 refresh 토큰은 다시 쓸 수 없습니다. 교체된 refresh 토큰이 다시 오면 탈취로 보고 해당 세션 전체를 끝냅니다.
- `POST /api/auth/logout`: 현재 세션을 끝내고 204를 반환합니다. access·refresh 모두 무효가 됩니다.
- `GET /api/auth/me`: `{"userId":"…","displayName":"…","termsAccepted":true,"termsVersion":"2026-11-13"}`
- 로그인·갱신 응답에도 `termsAccepted`, `termsVersion`이 포함됩니다.
- 로그인 응답의 `profileConsentRequired`가 `true`면 카카오가 선택 동의 항목(닉네임)을 받지 못해 닉네임을 주지 않은 상태입니다. 앱은 카카오 추가 항목 동의(`profile_nickname`)를 요청한 뒤 새 카카오 토큰으로 다시 로그인하며, 같은 사용자의 이름이 갱신됩니다. 동의하지 않으면 기본 이름 "꼭꼭 사용자"를 씁니다.

### 네이버 로그인 (서버 코드 교환)

네이버는 Client Secret이 앱에 들어가지 않도록 서버가 인가 코드를 교환합니다(`NAVER_CLIENT_ID`, `NAVER_CLIENT_SECRET`, `NAVER_CALLBACK_URL`). 네이버 개발자센터에는 `NAVER_CALLBACK_URL`과 똑같은 Callback URL을 등록합니다. 로컬 기본값은 `http://127.0.0.1:8098/api/auth/naver/callback`이고, 휴대폰은 `adb reverse`로 같은 주소에 연결합니다.

1. 앱이 임의의 code verifier(43~128자)를 만들고 `POST /api/auth/naver/start` `{"codeChallenge":"base64url(SHA-256(verifier))","installationId":"…"}`를 보냅니다. 응답 `{"authorizeUrl":"https://nid.naver.com/oauth2.0/authorize?…","expiresInSeconds":600}`
2. 앱이 `authorizeUrl`을 브라우저 탭(Custom Tab)으로 엽니다. 사용자가 네이버에서 로그인·동의합니다.
3. 네이버가 `GET /api/auth/naver/callback?code=…&state=…`로 돌아오면, 서버는 state(10분, 1회용)를 확인합니다. 그 뒤 Client Secret으로 네이버 토큰을 받아 `/v1/nid/me`에서 회원 ID와 별명(선택 동의)을 읽고, 네이버 토큰은 바로 삭제 요청합니다. 브라우저에는 앱으로 돌아가는 HTML(`intent://naver-login?code=…#Intent;scheme=kkokkkok;package=com.kkokkkok.android;end`, 대체 링크 `kkokkkok://naver-login?code=…`)을 반환합니다. 실패 시 `code` 대신 `error=cancelled|expired|failed`가 붙습니다.
4. 앱이 `POST /api/auth/naver/exchange` `{"code":"앱 링크의 code","codeVerifier":"1단계 verifier"}`를 보내면 카카오 로그인과 같은 형식의 응답(`provider: "naver"`)을 받습니다. code는 2분 동안 한 번만 쓸 수 있고, verifier가 맞지 않으면 401 `SOCIAL_LOGIN_EXPIRED`가 나며 code도 함께 폐기됩니다.

브라우저와 앱 링크에는 서비스 토큰이나 네이버 토큰이 실리지 않습니다. 다른 앱이 앱 링크를 가로채더라도 verifier가 없으면 로그인할 수 없습니다. 진행 중인 로그인은 서버 메모리에 몇 분만 보관하므로, 서버가 재시작되면 다시 로그인하면 됩니다. 같은 사람이라도 카카오와 네이버는 별도 사용자입니다. 오류: 400 `INVALID_CODE_CHALLENGE`, 429 `TOO_MANY_LOGIN_ATTEMPTS`, 503 `AUTH_NOT_CONFIGURED`(네이버 키 미설정).

**약관 동의(서버 저장).** 현재 약관 버전(`AUTH_TERMS_VERSION`, 기본 `2026-11-13`)에 필수 항목을 동의하지 않은 사용자는 `/api/auth/*` 외 모든 API에서 403 `TERMS_REQUIRED`를 받습니다. 동의 기록은 덮어쓰지 않고 이력으로 쌓입니다. 약관 문구가 바뀌면 버전을 올려 다시 동의를 받습니다.

```http
POST /api/auth/terms
Authorization: Bearer kka_…

{"termsVersion":"2026-11-13","serviceTerms":true,"privacy":true,"location":true,"marketing":false}
```

```json
{"currentVersion":"2026-11-13","accepted":true,"agreedVersion":"2026-11-13","marketing":false,"agreedAt":"2026-11-13T04:00:00Z"}
```

`serviceTerms`(서비스 이용약관)·`privacy`(개인정보 수집·이용)·`location`(위치정보 이용)은 필수, `marketing`(알림 수신)은 선택입니다. 필수 미동의는 400 `REQUIRED_TERMS_NOT_ACCEPTED`, 앱이 보낸 버전이 현재 버전과 다르면 409 `TERMS_VERSION_MISMATCH`입니다. `GET /api/auth/terms`는 같은 형식으로 현재 동의 상태를 반환합니다.
- 기본 수명은 access 60분(`AUTH_ACCESS_TOKEN_MINUTES`), refresh 30일(`AUTH_REFRESH_TOKEN_DAYS`)입니다. DB에는 토큰의 SHA-256 해시만 저장합니다.
- 오류: 401 `SOCIAL_TOKEN_INVALID`(카카오 토큰 무효·다른 앱), 401 `AUTH_REQUIRED`(서비스 토큰 없음·만료·로그아웃), 502 `SOCIAL_AUTH_UNAVAILABLE`, 503 `AUTH_NOT_CONFIGURED`(`KAKAO_APP_ID` 미설정), 504 `SOCIAL_AUTH_TIMEOUT`.

**데이터 소유권.** 로그인 모드에서는 사용자 ID가 데이터 소유자입니다. 사진은 업로드한 사용자에게 속하고 검사·다량 검사·편집·수정본은 원본 사진의 소유권을 따릅니다. 민감 장소·누적 기록·마이 통계·전체 삭제는 사용자 ID로 구분합니다. 서버는 클라이언트가 보낸 `X-Installation-Id`를 무시하고 인증된 사용자 ID로 바꿉니다. 다른 사용자의 항목은 존재 여부를 숨기도록 404로 응답합니다.

**기존 개발 데이터 연결.** `AUTH_LINK_INSTALLATION_DATA=true`일 때만 동작하는 개발용 이관입니다. 로그인 요청의 `installationId`로 저장된 민감 장소와 그 설치가 소유한 사진(파일럿 모드에서 업로드한 사진)을 로그인한 사용자에게 옮깁니다. 누적 기록은 장소를 따라갑니다. 소유자 없이 저장된 기존 `local` 모드 사진·검사·편집은 연결하지 않고 보존하며, 로그인 모드에서는 보이지 않습니다. 설치 ID는 인증 값이 아니므로 실제 배포에서는 이 옵션을 끕니다.

## 오류

```json
{"error":{"code":"INVALID_REQUEST","message":"필수 입력과 UUID 형식을 확인해 주세요."}}
```

400 입력 오류 / 401 앱 키 오류 / 404 작업·자산 없음 / 409 중복 키 충돌 / 413 용량 초과 / 415 형식 오류 / 429 요청 제한 / 502 Node 오류·잘못된 응답 / 503 서버 설정 누락 / 504 연결 실패·시간 초과.
Node 오류 본문은 개인정보 유출을 막기 위해 전달하지 않는다.

## 호출 예시 (PowerShell)

```powershell
$asset = curl.exe -s -X POST http://localhost:8080/api/assets -H "X-App-Api-Key: $env:APP_API_KEY" -F "photo=@C:/samples/synthetic.jpg" | ConvertFrom-Json
$inspectionKey = [guid]::NewGuid().ToString()
$body = @{ assetId = $asset.assetId } | ConvertTo-Json
curl.exe -X POST http://localhost:8080/api/inspections -H "X-App-Api-Key: $env:APP_API_KEY" -H "Idempotency-Key: $inspectionKey" -H "Content-Type: application/json" -d $body
curl.exe http://localhost:8080/api/inspections/11111111-1111-4111-8111-111111111111 -H "X-App-Api-Key: $env:APP_API_KEY"
```

## Spring 저장 책임

- POST 전에 요청 키와 입력 해시를 저장한다. Node 응답 검증 후 Node ID·상태를 연결한다.
- GET으로 Node 결과를 읽을 때 로컬 기록이 있으면 상태를 갱신한다. Node 연결 실패로 기존 완료 상태를 지우지 않는다.
- DB 상태 `submitting`은 Node 응답 미확정 상태다. API 응답 상태는 기존 queued/processing/completed/failed를 유지한다.
- API 응답 DTO의 inspectionId/status는 명시적 타입이며, 나머지 분석 상세 필드는 기존 JSON 키를 유지한다. 결과 내부 bbox·점수 스키마의 강제 검증은 아직 하지 않는다.
- 낙관적 잠금 충돌은 409 CONCURRENT_UPDATE이며 동일 키로 재시도한다.
- 서버 키는 단일 사용자 파일럿용이다. 현재 사용자 ID가 없으므로 compareHistory는 사용자별 이력이 구현된 기능을 의미하지 않는다.

## 비공개 파일럿 인증

`pilot` profile에서는 공용 앱 키 대신 초대 등록으로 발급한 설치별 Bearer 자격을 사용합니다. 설치 ID는 서버가 검증하고 사진·검사·편집·누적 기록 접근을 분리합니다. 기본 개발 모드의 기존 요청·응답은 유지합니다. [등록·오류·운영 예시](pilot-access.md)를 참고하세요.
