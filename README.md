# 꼭꼭 Spring Boot 백엔드

Java 17 / Spring Boot 4.1.2 / Gradle Wrapper 기반 통합 검사 API 서버입니다.

앱 → Spring Boot(입력 검증·검사 작업 저장·접근 키·오류 처리) → 분석 드라이버 흐름입니다. 기본 `stub` 드라이버는 고정된 합성 결과를 돌려줘서 Node 서버 없이 화면부터 HTTP 응답까지 확인할 수 있습니다. 실제 사진을 분석하지 않으며 모든 응답에 `mock: true`를 표시합니다. 파이프라인이 준비되면 `NodeAnalysisClient` 등 실제 드라이버로 설정을 바꿉니다.

## 실행 (PowerShell)

```powershell
$env:GRADLE_USER_HOME = Join-Path (Get-Location) '.gradle-user'
$env:APP_API_KEY = '개발용-비밀키로-교체'
$env:ANALYSIS_PROVIDER = 'stub'
$env:SERVER_ADDRESS = '127.0.0.1'
.\gradlew.bat bootRun
```

기본 포트는 8080, 바인딩은 127.0.0.1입니다. `.env.example`은 참고용이며 `.env`를 자동 로드하지 않습니다. 키는 저장소에 넣지 않습니다. API 호출은 `X-App-Api-Key`에 위에서 지정한 개발 키를 넣습니다.

Android 에뮬레이터와 로컬에서 연결할 때는 앱에 API 키를 넣지 않도록 `local` 프로필을 사용할 수 있습니다. 이 프로필은 API 키 검사를 끄며, 서버는 loopback 주소에만 바인딩한 상태로 실행합니다.

```powershell
$env:SPRING_PROFILES_ACTIVE = 'local'
$env:ANALYSIS_PROVIDER = 'stub'
$env:SERVER_ADDRESS = '127.0.0.1'
.\gradlew.bat bootRun
```

Android 에뮬레이터에서 사용할 서버 주소는 `http://10.0.2.2:8080`입니다. `local` 프로필은 로컬 개발용으로만 사용하고 원격 또는 운영 서버에 적용하지 않습니다.

Node 분석 서버를 명시적으로 연결할 때만 다음 설정을 사용합니다. Node API는 확정된 꼭꼭 파이프라인 계약과 맞춰야 합니다.

```powershell
$env:ANALYSIS_PROVIDER = 'node'
$env:NODE_ANALYSIS_BASE_URL = 'http://127.0.0.1:3000'
$env:NODE_ANALYSIS_API_KEY = 'Node와-합의한-비밀키'
```

- `POST /api/inspections`: 갤러리에 보관된 사진의 `assetId`를 받아 단독 분석 시작
- `GET /api/inspections/{id}`: 진행 상태·bbox·위험 요소·반복 노출 결과 조회
- `GET /api/inspections?assetId={id}`: 사진 한 장의 단독 분석 이력 조회
- `POST /api/inspection-batches`, `GET /api/inspection-batches/{batchId}`: 여러 사진을 각각 독립적으로 분석하고 묶음·사진별 상태 조회
- `POST /api/edits`, `GET /api/edits/{editId}`: 분석 단서 선택과 모의 보호 편집 결과 조회
- `GET /api/geocoding/search`, `GET /api/geocoding/reverse`: 지도 화면용 주소·장소 검색과 좌표의 주소 조회 (서버의 `KAKAO_REST_API_KEY` 필요, [위치 검색 API](docs/inspection-api.md#위치-검색-api-카카오-로컬))
- `GET /actuator/health`: Spring 서버 상태 (Node 가용성을 뜻하지 않음)

분석 시작 요청은 `{"assetId":"..."}` JSON과 `Idempotency-Key` 헤더를 사용합니다. 기본 stub은 첫 응답에서 `queued`, 조회 시 `completed`와 합성 단서를 반환합니다. 이 결과는 실제 사진 분석이 아니며 `mock: true`로 표시합니다.

다량 분석은 최대 20장의 기존 자산을 묶어 단독 분석을 각각 시작합니다. 사진별 EXIF GPS가 없을 때만 각 항목의 `locationFallback`을 적용합니다. 사진 간 비교나 누적 점수 계산은 하지 않으며, 분석 항목 ID와 부분 실패를 묶음 응답에서 따로 확인합니다. API JSON은 [검사 API 문서](docs/inspection-api.md#다량-단독-분석)와 [OpenAPI 초안](docs/openapi.yaml)에 있습니다.

보호 편집은 `EDITING_PROVIDER=stub`(기본값)과 `EDITING_PROVIDER=openai`를 지원합니다. stub은 원본 복사본을 저장하고 `mock: true`로 표시합니다. OpenAI provider는 선택한 분석 단서의 bbox를 한 mask로 합쳐 한 번의 이미지 편집 요청으로 보냅니다. API 키는 환경 변수 `OPENAI_API_KEY`로 설정하며, 실제 편집은 비용이 발생하고 외부 API에 사진이 전송됩니다. 상세 설정은 `docs/inspection-api.md`와 `.env.example`을 참고하세요.

편집 모델의 시각 품질은 분석 파이프라인과 별도로 확인할 수 있습니다. 실제 사진과 수동 지정 영역으로 실행하는 로컬 도구는 [보호 편집 품질 테스트 안내](tools/protection_edit_eval/README.md)를 참고하세요.
브라우저에서 편집 모델을 비교하려면 같은 안내의 **브라우저에서 여러 모델 비교** 절을 따라 로컬 테스트 페이지를 실행하면 됩니다.

[요청·응답·오류·Node 구현 요구사항](docs/inspection-api.md)을 참고하세요.
[프론트 연동용 OpenAPI 초안](docs/openapi.yaml)도 함께 제공합니다. 현재 코드 범위의 초안이며 최종 운영 계약은 아닙니다.

## 빌드 및 검증

```powershell
$env:GRADLE_USER_HOME = Join-Path (Get-Location) '.gradle-user'
.\gradlew.bat build --no-daemon
java -jar build/libs/backend-0.0.1-SNAPSHOT.jar
```

테스트는 모의 HTTP Node 서버와 고정 stub 결과를 사용합니다. 실제 OpenAI나 AWS 분석을 호출하지 않습니다. `stub` 모드는 HTTP Node 서버에 연결하지 않고 작업 결과를 메모리에 보관하므로 서버 재시작 후에는 모의 작업을 조회할 수 없습니다. `node` 모드는 서버 주소 미설정 시 503, 연결 실패 시 504로 응답합니다.

보호 편집이 수정 영역 밖을 원본 그대로 두는지는 `EditPreservationTest`(합성 사진, 테스트에 포함)로 확인합니다. 실제 사진은 아래 도구로 확인합니다. 사진과 결과는 저장소 밖에 두고 커밋하지 않습니다.

```bash
# AI 호출 없음: 실행 폴더(original.<ext>, cues.json, result.<ext>)의 영역별 픽셀 차이와 leaks-*.png
./gradlew editLeakReport --args="<실행 폴더>[@<결과 파일 이름>] ..."
# AI 호출 없음: 편집 영역만 그레이 마스크(<이름>.png)로 저장
./gradlew editLeakReport --args="<실행 폴더>@mask:<이름> ..."
# AI 호출 없음: editOnlineRun이 남긴 모델 원본 응답을 이전·현재 색감 보정으로 각각 합성해 비교
./gradlew editBlendCompare --args="<실행 폴더>@<결과 파일 이름> ..."
# AI 호출 없음: 사진 목록(<이름>|<사진>|<raw.png>|<srgb.png>)의 색 프로파일·저장 형식 확인
./gradlew editPhotoSurvey --args="<목록 파일>"
# 유료 OpenAI 편집(지시할 때만): 실행 폴더마다 <EDIT_RESULT_STEM, 기본 result-new>.<ext>와 모델 원본 응답(-raw-<n>.png) 생성,
# 호출 수 한도 안에서 병렬 실행
OPENAI_API_KEY=... EDIT_PARALLEL=4 EDIT_CALL_BUDGET=20 ./gradlew editOnlineRun --args="<실행 폴더> ..."
```

기본 개발 모드의 공유 앱 키는 단일 사용자용 접근 제어이며 설치 ID 자체가 인증 수단은 아닙니다. 여러 기기의 비공개 파일럿에는 아래 pilot profile의 초대 등록과 설치별 소유권 검사를 사용합니다. 분석 작업 메타데이터는 Spring의 JPA 저장소에서 관리합니다. 계정 로그인·여러 기기 간 계정 동기화는 아직 제공하지 않습니다. 브라우저의 교차 출처 CORS는 아직 열지 않았으며 실제 프론트 주소 확정 후 허용 목록을 설정합니다.

이미지 자산 API는 `POST /api/assets` 업로드, `GET /api/assets` 목록, `GET /api/assets/{assetId}` 상세, `GET /api/assets/{assetId}/content` 이미지 읽기, 라벨·촬영 위치 변경, `DELETE /api/assets/{assetId}` 삭제를 제공합니다. 파일은 `ASSET_STORAGE_ROOT`(기본 `./private-data/assets`) 아래 로컬에 저장하고 메타데이터·라벨은 H2에 저장합니다. JPEG/PNG/WebP만 허용하며 최대 10MB입니다. EXIF 촬영 시각과 GPS를 추출하지만 응답에는 원시 GPS를 노출하지 않습니다. EXIF 누락·손상은 업로드 실패 사유가 아닙니다.

누적 분석 개발 API는 `/api/places`, `/api/places/{placeId}/assets`, `/api/cumulative-runs`를 제공합니다. 점수 규칙은 `cumulative-score-v1-provisional`로 표시하며 로그인 제외 파일럿에서 검토합니다. 입력·응답 예시와 한계는 [검사 API 문서](docs/inspection-api.md#누적-분석-개발-api-v1-provisional)를 참고하세요.

기본 개발 모드를 공개하지 않습니다. 파일럿은 설치별 접근 분리와 S3 저장 선택을 지원하지만 계정 로그인·공개 서비스 운영 검증·실제 클라우드 배포 검증은 포함하지 않습니다. 실제 AWS 구성과 데이터 이관·백업 복구는 별도 확인해야 합니다.

## 협업

최신 main에서 작업 브랜치를 만들고 PR로 Squash 병합합니다. Conventional Commits 및 GitHub Flow를 따르며 작업 원칙은 [AGENTS.md](AGENTS.md)를 참고하세요.

## 계층 구조

```text
com.kkokkkok.backend
├── apiPayload       공통 오류 응답 / exception 예외 처리
├── config           Node HTTP 클라이언트 설정, 개발용 접근 키 필터
├── client           AnalysisClient 인터페이스, Node HTTP 구현
├── converter        Node 응답 → API 응답 DTO 변환
├── domain           Inspection / ImageAsset JPA 엔티티
├── repository       검사·이미지 자산 Spring Data JPA 저장소
├── service          검사 흐름, 이미지 저장소·EXIF 추출, DB 업무 흐름
├── validation       사진·장소 입력 검증과 요청 해시 계산
├── web
│   ├── controller   HTTP 입력/출력
│   └── dto          요청·응답 타입
└── BackendApplication
```

Controller → Service → Validator / Client / Converter / Store → Repository 흐름입니다.
Service는 외부 HTTP 호출 중 DB 트랜잭션을 유지하지 않습니다. Node 통신 구현을 바꾸더라도 Controller의 API는 유지할 수 있습니다. 기존 JSON을 감싸는 새 성공 envelope는 추가하지 않았습니다.

## 로컬 DB

기본 DB는 파일 H2(`private-data/backend`)입니다. 최초 실행 시 생성되고 재시작 후에도 검사 요청 메타데이터가 남습니다. 테스트는 메모리 H2를 사용합니다.

`inspections` 테이블: request_id(PK, Idempotency-Key), asset_id, fingerprint(SHA-256), inspection_id(Node ID, UNIQUE), status, created_at, updated_at, version(낙관적 잠금).

원본 사진은 이미지 자산 저장소에 있으며, 분석 작업은 `asset_id`로 연결됩니다. 전체 분석 결과는 이 테이블에 저장하지 않습니다. 요청 해시에는 자산 ID와 파일 내용이 반영됩니다. Node가 실제 결과를 보관하며, 조회 시 Spring은 상태를 갱신합니다. 이전 버전에서 생성한 Node 작업도 GET으로 조회할 수 있지만 Spring에 요청 기록이 없는 작업은 새 DB 기록을 자동 생성하지 않습니다.

동일 요청 키+다른 입력은 409입니다. 동일 키+같은 입력은 Node에 동일 키를 다시 보내므로 Node의 중복 실행 방지도 필요합니다. 통신 실패 시 `submitting` 상태가 남아 같은 키로 재시도할 수 있습니다. 이 상태는 Node 분석 실패 판정이 아닙니다.

`DB_URL`, `DB_USERNAME`, `DB_PASSWORD`로 DB 연결을 설정할 수 있습니다. 기본 H2와 배포용 PostgreSQL 드라이버를 포함합니다. `postgres` profile은 Flyway 마이그레이션과 `ddl-auto=validate`를 사용합니다. [배포 환경 안내](deploy/README.md)를 참고하세요.

Docker로 로컬 배포 환경을 확인하려면 [컨테이너 실행 안내](deploy/README.md)를 참고하세요.

## 로컬 준비 데이터

`SEED_DIR`에 준비 데이터 폴더를 지정하면, 이미 검사를 마친 사진과 테스트 장소를 처음 로그인한 계정에 넣어 사진을 다시 검사하지 않고 누적 분석을 돌려 볼 수 있습니다. 로컬 개발 전용이며 기본값은 꺼짐입니다. 폴더 형식과 분석 기록 복사 방법은 [로컬 준비 데이터](docs/local-seed.md)를 참고하세요. 실제 사진과 좌표가 든 폴더는 커밋하지 않습니다.

누적 분석 점수는 `CUMULATIVE_SCORE_BASE_URL`(loopback 전용)을 설정하면 누적 점수 서비스가 계산하고, 비워 두면 임시 계산을 씁니다. [누적 점수 서비스 연결](docs/inspection-api.md#누적-점수-서비스-연결-선택)을 참고하세요.

## 카카오 로그인 모드

`AUTH_ENABLED=true`와 `KAKAO_APP_ID`(카카오 콘솔의 숫자 앱 ID)를 설정하면, 앱의 카카오 로그인 토큰을 서버가 검증하고 사용자별로 사진·검사·편집·누적 기록·민감 장소를 분리합니다. 이 모드에서는 공유 앱 키 대신 서비스 access token을 사용하며 `pilot` profile과 함께 켤 수 없습니다. 로그인 전 개발 데이터 중 같은 설치 ID의 장소만 옮기려면 개발 환경에서 `AUTH_LINK_INSTALLATION_DATA=true`를 사용합니다. 네이버 로그인은 `NAVER_CLIENT_ID`·`NAVER_CLIENT_SECRET`을 서버에만 두고 서버가 인가 코드를 교환합니다(콜백 `NAVER_CALLBACK_URL`을 네이버 개발자센터에 등록). 요청·응답과 소유권 규칙은 [로그인 API](docs/inspection-api.md#로그인-api-카카오-로그인-모드)를 참고하세요.

## 팀원·멘토 비공개 파일럿

`pilot` profile에서 초대 코드로 최초 1회 기기를 등록하고 설치별 자격으로 사진·검사·편집·누적 기록 접근을 분리할 수 있습니다. 기본/로컬 개발 모드에는 이 보장이 없습니다. 원격 배포에는 `postgres,pilot`과 HTTPS를 사용합니다. 기존 공유 데이터는 자동으로 특정 기기에 배정하지 않습니다. [등록 API와 운영 안내](docs/pilot-access.md)를 참고하세요.
