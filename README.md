# Draw-float — 아이 손그림 응모 · 태블릿 플로팅

매장 테이블 QR → 부모님 휴대폰에서 아이 그림 촬영/업로드 → 배경(흰 종이) 자동 제거 → 테이블 태블릿 위를 20분간 떠다님 → (선택) 응모 → 허브에서 추첨.

기존 미니게임·관제(xmas_*)와는 연결되지 않습니다. 같은 Supabase 프로젝트와 관리자 계정만 함께 사용합니다.

## 구성

| 폴더 | 내용 |
|---|---|
| `web/` | 고객용 페이지 (GitHub Pages). `?s=매장이름표&t=테이블번호` |
| `android/` | 허브 앱 (`com.peli.drawfloat`). 관리 화면 + 다른 앱 위에 그림을 띄우는 투명 오버레이 |
| `supabase/draw.sql` | 테이블·함수. Supabase SQL Editor에서 1회 실행 (여러 번 실행해도 안전) |

## 처음 설정 순서

1. **Supabase → SQL Editor**에 `supabase/draw.sql` 전체를 붙여 넣고 RUN
2. **APK 설치**: 저장소 Releases(또는 Actions → Build APK → Artifacts)에서 `DrawFloat-hub-*.apk`를 받아 태블릿에 설치
3. 허브 앱 **설정 탭**: 서버 주소(기본값 그대로), 공개 키(anon 또는 `sb_publishable_…`), 매장 이름표(예: `goun`) 저장 → 관제앱 이메일·비밀번호로 로그인
4. **홈 탭**에서 「그림 플로팅」 켜기 → '다른 앱 위에 표시' 허용 → 「테스트 그림 띄우기」로 확인
5. **QR 만들기 탭**에서 테이블 번호 범위를 넣고 「이미지로 저장」 → 갤러리 `Pictures/DrawFloat`의 A4 이미지를 인쇄해 테이블에 부착

## 선택 설정 (GitHub → Settings → Secrets and variables → Actions)

| 이름 | 용도 |
|---|---|
| `DRAW_KEYSTORE_B64`, `DRAW_KEYSTORE_PASS` | 고정 서명 키. 넣어 두면 새 버전을 지우지 않고 업데이트 설치할 수 있음 |
| `PELI_SB_KEY` (+ 선택 `PELI_SB_URL`) | 고객 페이지에 공개 키를 내장. 넣으면 허브 설정의 「QR 주소에 공개 키 넣기」를 꺼서 QR을 더 단순하게 만들 수 있음 |

## 동작 요약

- **누끼**: `web/cutout.js` — 브라우저 안에서 자동 처리(고객 선택 없음), 원본 사진은 서버로 보내지 않음.
  1. 종이 영역을 찾아 책상 등 바깥 제거
  2. 조명 평탄화 후 **흰 배경은 무조건 투명** 처리
  3. Meta [AnimatedDrawings](https://github.com/facebookresearch/AnimatedDrawings)(MIT)의 `segment()`(적응형 이진화 → 닫기·팽창 → 테두리 flood fill)를 JS로 옮겨 그림 실루엣을 구하고, 실루엣 밖 잡티 제거
  4. **주변 흰 비율이 40% 이상인 곳의 흰 부분은 잘라내고**, 40% 미만(색이 빽빽한 곳)의 작은 흰 틈은 메워서 색칠이 단단해 보이게 함
- **예시 그림**: `web/samples/` 병아리·공룡·물고기 — 그림이 없는 손님도 바로 띄워볼 수 있음
- **플로팅** (`FloatService.kt`, 네이티브): 그림마다 작은 창을 띄워 그림이 없는 곳은 주문 화면을 그대로 터치 가능. 떠다니며 천천히 회전(춤 없음), 화면 끝에선 절반쯤 밖으로 나갔다가 다시 돌아오고, 그림을 터치하면 반대쪽으로 톡 밀려남(휙 밀면 그 방향으로). `Hi / 안녕 / 고마워` 말풍선이 작게 잠깐 떴다 사라지고, 응모 그림 아래에는 추첨일 표시.
- **저장**: 그림·휴대폰 번호·업로드 일시는 Supabase `draw_entries`에 저장, 응모 그림은 태블릿 갤러리 `Pictures/DrawFloat`에도 저장. 응모 내역은 CSV(`Download/DrawFloat`)로 내보내기 가능.
- **추첨**: 회차 시작일~추첨일 응모자 중 등수별 무작위 선택(한 번호 1회 당첨). 경품은 허브의 메뉴 목록에서 선택.
- **개인정보**: 응모 시 수집·이용 동의 필수. 보관일(기본 90일)이 지나면 허브가 하루 한 번 자동 삭제.

## 참고
- `draw_admins` 테이블에 이메일을 넣으면 그 계정만 허브 관리 기능을 쓸 수 있습니다(비어 있으면 로그인한 계정 모두 허용).
- QR 코드 생성: [qrcode-generator](https://github.com/kazuhikoarase/qrcode-generator) (MIT)
