# 로컬 준비 데이터 (seed)

이미 단독 검사를 마친 사진을 테스트 데이터로 넣어 두고, 사진을 다시 검사하지 않고 누적 분석을 돌려 보기 위한 기능입니다. 로컬 개발 전용이며 배포 환경에서는 설정하지 않습니다.

`SEED_DIR`(속성 `seed.dir`)에 준비 데이터 폴더를 지정하면 켜집니다. 비워 두면 아무것도 하지 않습니다.

## 폴더 형식

묶음 하나는 `manifest.json`이 있는 폴더입니다. `SEED_DIR` 자체가 묶음이어도 되고, 바로 아래 폴더마다 묶음을 하나씩 두어도 됩니다(예: `service`, `lab`).

```
<SEED_DIR>/<묶음>/
  manifest.json
  photos/01.jpg ...
  analysis/runs/<검사 ID>.json      # 분석 서버의 기록 (백엔드는 읽지 않음)
  analysis/images/<검사 ID>.jpg
```

`manifest.json` (값은 합성 예시):

```json
{
  "version": 1,
  "places": [
    { "name": "테스트 장소", "category": "other", "latitude": 10.0, "longitude": 20.0, "radiusMeters": 500,
      "inspectionIds": ["cccccccc-0000-4000-8000-000000000001"] }
  ],
  "photos": [
    {
      "file": "photos/01.jpg",
      "contentType": "image/jpeg",
      "latitude": 10.0001,
      "longitude": 20.0001,
      "capturedAt": "2026-01-02T03:04:05",
      "labels": [],
      "inspectionId": "cccccccc-0000-4000-8000-000000000001"
    }
  ]
}
```

- `inspectionId`는 분석 서버가 가진 검사 기록의 ID입니다. `latitude`/`longitude`/`capturedAt`은 없으면 `null`입니다.
- `places`는 없어도 됩니다(장소 하나만 적는 `place`도 받습니다). `category`는 `home`·`work`·`school`·`other`, `radiusMeters`는 100·300·500·1000 중 하나입니다.
- 장소의 `inspectionIds`에 적힌 사진은 그 장소에 연결되어, 앱의 누적 분석에서 그 장소를 고르면 미리 선택됩니다.
- 계정에 같은 이름의 장소가 이미 있으면 새로 만들지 않고 그 장소에 사진을 연결합니다. 원래 쓰던 장소와 섞이지 않도록 준비 데이터의 장소 이름은 구분되게 짓습니다(예: `테스트 · 학교`).
- `kkokkkok-multi-research-poc`의 누적 분석 사진으로 묶음을 만들려면 그 저장소에서 `node scripts/export-app-seed.mjs <SEED_DIR>/lab`을 실행합니다.

## 동작

- 로그인 모드(`AUTH_ENABLED=true`): 서버 시작 때 이미 있는 계정에, 그리고 로그인할 때 그 계정에 넣습니다. 사진은 원본 사진과 완료된 검사로 들어가고, 장소와 사진 연결은 준비 사진을 가진 계정에 한 번만 추가됩니다.
- 검사 ID는 DB에서 유일하므로 준비 사진은 DB마다 한 번만 들어갑니다. 즉 **처음 로그인한 계정**이 준비 사진을 갖습니다. 이미 들어 있는 검사는 건너뛰므로 여러 번 실행해도 중복되지 않습니다.
- 로그인을 끈 경우(`AUTH_ENABLED=false`): 시작할 때 소유자 없이 사진만 넣습니다. 장소는 앱 설치 ID에 속하므로 앱에서 직접 등록합니다.
- 파일럿 모드(`app.pilot.enabled=true`)에서는 동작하지 않습니다.
- 준비 데이터를 넣다가 실패해도 로그인과 서버 시작은 계속됩니다. 로그에는 넣은 사진 수만 남깁니다.

## 분석 기록 복사

백엔드는 누적 분석 때 분석 서버에서 검사 결과를 읽고, 누적 점수 서비스는 같은 기록에서 단서의 규칙 판정을 읽습니다. 그래서 `analysis/` 아래 파일을 분석 서버의 데이터 폴더에 복사해 두어야 합니다.

```powershell
Copy-Item "$env:SEED_DIR\analysis\runs\*" "<ANALYSIS_DATA_DIR>\paper\runs\"
```

```powershell
Copy-Item "$env:SEED_DIR\analysis\images\*" "<ANALYSIS_DATA_DIR>\paper\images\"
```

누적 점수 서비스(`kkokkkok-multi-research-poc`)는 `KKOK_SERVICE_RUNS`가 가리키는 `<ANALYSIS_DATA_DIR>\paper\runs`를 읽습니다.

## 저장소에 들어 있는 준비 데이터 (`seed/`)

2026-12-10부터 저장소의 `seed/` 폴더에 준비 데이터 묶음이 들어 있습니다. 저장소를 받은 뒤 `SEED_DIR`로 이 폴더를 가리키면 됩니다.

```powershell
$env:SEED_DIR = "$PWD\seed"
```

| 묶음 | 내용 |
| --- | --- |
| `lab` | 누적 분석 연구에 쓴 사진 69장(2026-12-11에 시연용으로 `집 당산` 6장을 뺌. `집 합정`은 한 장씩 편집해도 남는 위험(G1·G13)이 나오도록 18장 그대로 둠), 장소 5곳(`테스트 · 집 금천구`·`집 당산`·`집 합정`·`학교`·`회사 충무로`). `multi-research/`는 누적 점수 서비스의 `private-data`에 넣는 구역 분석 결과입니다 |
| `service` | 앱으로 검사한 사진 10장, 장소 1곳 |
| `테스트_금천구_장소조합발견예시` | 장소 조합 발견 예시 사진 4장 |
| `테스트_합정_장소조합발견예시` | 장소 조합 발견 예시 사진 6장 |

묶음마다 `analysis/` 아래 파일을 위 "분석 기록 복사"대로 분석 서버의 데이터 폴더에 복사해야 합니다(위 표의 묶음 이름을 `$env:SEED_DIR\<묶음>\analysis\...`로 넣습니다).

## 주의

`seed/`에는 실제 사진과 촬영 좌표, 분석 결과가 들어 있습니다. 이 저장소의 원칙(실제 사진·좌표·분석 결과는 커밋하지 않는다)의 예외로, 팀원이 같은 테스트 데이터를 쓰도록 2026-12-10에 넣었습니다. 그 밖의 실제 사진·좌표는 지금처럼 커밋하지 않습니다.
