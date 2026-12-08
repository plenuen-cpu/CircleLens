# CircleLens 0.3.0

Android 11+ 개인용 화면 도구. 빠른 설정 타일·플로팅 버튼·홈 버튼 길게 누르기(Assist) 중 하나로 실행 → 화면 캡처 → 자유곡선/드래그의 외접 사각형 선택 → **기기 안 OCR** → 하단 [취소] [복사] [번역] [검색].

- **복사**: 인식된 텍스트를 클립보드로 (Android 13+ 는 시스템 복사 알림이 함께 뜹니다)
- **번역**: 한글이 있으면 영어로, 없으면 한국어로 Google 번역 연결(앱 또는 웹)
- **검색**: 선택 영역만 Google Lens로 전달
- OCR은 Google ML Kit `text-recognition-korean:16.0.1` 번들 모델로 처리합니다. API 키도, 앱의 인터넷 권한도 없습니다. 글자가 잡히지 않으면 설정에 따라 바로 Lens로 넘어가거나 [검색] 버튼을 기다립니다.
- 화면 전체는 RAM에만 유지하고 잘라 낸 선택 영역은 OCR·전송에만 쓰고 즉시 recycle 합니다. 전송 파일은 캐시에 두었다가 2분 뒤 삭제를 시도하고, 프로세스가 종료되면 다음 캡처/서비스 연결 시 정리합니다. 설정 화면에서 수동 삭제 가능.

## 빌드

JDK 17 / SDK 35 / Gradle 8.9. `gradle assembleRelease`(서명은 `../keystore/keystore.properties` 또는 CI 환경변수) 또는 `ci/build.sh`. GitHub Actions(`Build CircleLens APK`)가 `KEYSTORE_BASE64` 등 4개 Secret으로 Release 서명 APK를 만들어 Artifacts에 올립니다. APK 설치 후 접근성 설정에서 CircleLens를 켜고, 필요하면 Android 13+ 제한된 설정 허용을 켭니다. 빠른 설정 편집에서 타일 추가 또는 앱에서 플로팅 버튼 켜기.

## 릴리스

- `v0.3.0` — Release 서명(`CN=CircleLens, O=Plenuen, C=KR`, SHA-256 `e949ac8c…`), versionCode 4. 한국어 OCR 모델 포함으로 APK 약 51MB.
- `v0.2.1` — Release 서명 첫 배포(versionCode 3). 같은 서명이라 이후 버전은 덮어쓰기 업데이트가 됩니다.

## 검증 필요

실기기 테스트는 사용자가 직접 합니다. Lens 공유 Activity는 Google 앱 버전에 따라 달라지고, 수신 Activity가 없으면 오류를 표시합니다. 보안 화면은 캡처할 수 없습니다. 가로/세로 선택 위치, 타일 패널 닫힘, OCR 인식률(작은 글씨·기울어진 글씨), 번역 앱 연결, 캐시 삭제를 확인해야 합니다. 선택 중에는 화면을 회전하지 않는 것을 권장합니다. 플로팅 버튼은 서비스 재시작 시 꺼집니다.
