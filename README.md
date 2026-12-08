# CircleLens 0.3.2

Android 11+ 개인용 화면 도구. 빠른 설정 타일·플로팅 버튼·홈 버튼 길게 누르기(Assist) 중 하나로 실행 → 화면 캡처 → 자유곡선/드래그의 외접 사각형 선택 → **자동 검색 + 기기 안 OCR**.

- **자동 검색(기본)**: 영역을 그리고 손을 떼면 **즉시 Google Lens가 열리고** 선택 화면은 닫힙니다. 동시에 같은 영역을 기기 안에서 읽어, 글자가 잡히면 화면 아래에 작은 **[복사] [번역] ✕** 플로팅 바를 띄웁니다(Lens 화면 위에도 표시). 바는 25초 뒤 스스로 사라지고, 새 캡처를 시작하거나 서비스가 중단되면 즉시 제거됩니다.
  - **복사**: 인식된 전체 텍스트를 클립보드로 (Android 13+ 는 시스템 복사 알림이 함께 뜹니다)
  - **번역**: 한글이 있으면 영어로, 그 밖에는 한국어로 Google 번역 연결(앱 또는 웹)
- **수동 검색(설정에서 자동 검색 끔)**: 선택 화면 안에서 OCR 후 [취소] [복사] [번역] [검색] 표시. 글자가 없으면 [취소] [검색]만.
- **다국어 OCR**: ML Kit 번들 모델 `text-recognition-korean/japanese/chinese:16.0.1` 세 개를 동시에 돌리고 결과를 고릅니다 — 한글이 잡히면 한국어 결과, 가나가 잡히면 일본어 결과, 그 밖에 한자가 잡히면 중국어 결과, 영어·숫자만 있으면 가장 긴 결과. API 키나 OCR 서버 호출은 없습니다(매니페스트의 INTERNET 권한은 ML Kit 라이브러리가 넣는 것으로 OCR에는 쓰이지 않습니다).
- **어시스턴트 호출은 앱 화면을 건드리지 않습니다**: 홈 버튼 길게 누르기로 실행되는 `TriggerActivity`는 `taskAffinity=""` + `singleInstance` + `noHistory`로 MainActivity와 다른 태스크에 격리되어 있고, 투명 테마(`Theme.Translucent.NoTitleBar`)에 전환 애니메이션을 끕니다. 그래서 홈 버튼을 길게 눌러도 CircleLens 메인/설정 화면이 백그라운드에서 앞으로 끌려 올라오지 않고, 캡처되는 화면은 원래 보던 화면 그대로입니다.
- 화면 전체는 RAM에만 유지하고 잘라 낸 선택 영역은 OCR·전송에만 쓰고 즉시 recycle 합니다. 전송 파일은 캐시에 두었다가 2분 뒤 삭제를 시도하고, 프로세스가 종료되면 다음 캡처/서비스 연결 시 정리합니다. 설정 화면에서 수동 삭제 가능.

## 빌드

JDK 17 / SDK 35 / Gradle 8.9. `gradle assembleRelease`(서명은 `../keystore/keystore.properties` 또는 CI 환경변수) 또는 `ci/build.sh`. GitHub Actions(`Build CircleLens APK`)가 `KEYSTORE_BASE64` 등 4개 Secret으로 Release 서명 APK를 만들어 Artifacts에 올립니다. APK 설치 후 접근성 설정에서 CircleLens를 켜고, 필요하면 Android 13+ 제한된 설정 허용을 켭니다. 빠른 설정 편집에서 타일 추가 또는 앱에서 플로팅 버튼 켜기.

Universal APK 한 파일이며 ABI split/filter는 두지 않습니다(arm64-v8a, armeabi-v7a, x86, x86_64 포함).

## 릴리스

- `v0.3.2` — versionCode 6. 홈 버튼 길게 누르기(어시스턴트) 호출 시 CircleLens 메인/설정 화면이 앞으로 끌려 올라와 캡처되던 문제 수정(`TriggerActivity` 태스크 분리·투명 테마·비동기 캡처 350ms 지연 후 즉시 종료).
- `v0.3.1` — Release 서명(`CN=CircleLens, O=Plenuen, C=KR`, SHA-256 `e949ac8c…`), versionCode 5. 자동 검색 시 즉시 Lens + 하단 플로팅 액션 바, 한국어·일본어·중국어 OCR 동시 인식. APK 약 53MB.
- `v0.3.0` — versionCode 4. 온디바이스 한국어 OCR과 [취소] [복사] [번역] [검색] 버튼. APK 약 51MB.
- `v0.2.1` — Release 서명 첫 배포(versionCode 3). 같은 서명이라 이후 버전은 덮어쓰기 업데이트가 됩니다.

## 검증 필요

실기기 테스트는 사용자가 직접 합니다. Lens 공유 Activity는 Google 앱 버전에 따라 달라지고, 수신 Activity가 없으면 오류를 표시합니다. 보안 화면은 캡처할 수 없습니다. 가로/세로 선택 위치, 타일 패널 닫힘, OCR 인식률(작은 글씨·기울어진 글씨·일본어·중국어), Lens 화면 위 플로팅 바 위치와 터치, 번역 앱 연결, 캐시 삭제를 확인해야 합니다. v0.3.2부터는 **홈 버튼 길게 누르기로 호출했을 때 CircleLens 메인/설정 화면이 잠깐이라도 보이거나 캡처에 섮이지 않는지**, 앱을 열어 둔 상태에서 길게 눌러도 메인 화면이 앞으로 올라오지 않는지를 기기에서 확인해야 합니다. 선택 중에는 화면을 회전하지 않는 것을 권장합니다. 플로팅 버튼은 서비스 재시작 시 꺼집니다.
