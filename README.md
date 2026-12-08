# CircleLens 0.4.1

Android 11+ 개인용 화면 도구. 빠른 설정 타일·플로팅 버튼·홈 버튼 길게 누르기(Assist) 중 하나로 실행 → 화면 캡처 → 대기 화면에서 **구글 검색 / 전체 번역**, 또는 자유곡선·드래그로 영역을 그려 **자동 검색(Lens)**.

- **대기 화면 하단 두 줄**: 아무것도 그리지 않았을 때 화면 아래에 **[ G Google 검색… ] [ 🌐 전체 번역 ] [ ✕ ]** (1줄)와 **[ ✨ Gemini에게 물어보기… ]** (2줄)가 보이고, 그리기 시작하면 사라집니다.
  - **Google 검색**: 탭하면 키보드가 올라온 검색 입력창이 뜨고, 입력 후 Enter/검색 시 `google.com/search?q=…`로 이동한 뒤 오버레이가 닫힙니다.
  - **Gemini에게 물어보기**: 탭하면 "Gemini에게 질문 입력…" 입력창이 뜨고, Enter/전송 또는 [보내기]를 누르면 입력한 질문 그대로 Gemini 앱(`com.google.android.apps.bard`)에 공유 인텐트(`ACTION_SEND`, `text/plain`)로 전달합니다. Gemini 앱이 없거나 실행이 안 되면 질문을 클립보드에 복사해 토스트로 알리고 `https://gemini.google.com/app`을 엽니다.
  - **전체 번역**: 화면을 유지한 채 스크린샷 전체를 다국어 OCR로 읽어 줄마다 언어를 판별하고, **한글 줄은 한국어→영어**, 그 밖의 줄은 **영어/일본어/중국어→한국어**로 ML Kit 온디바이스 번역을 수행합니다. 필요한 모델은 자동 다운로드하며 상단에 "번역 모델 준비 중…"을 표시하고, 완료되면 각 줄의 boundingBox 자리에 둥근 어두운 배경(`0xD917212E`) + 흰 글씨로 번역문을 덮어 그립니다. 하단 **[원문 보기/번역 보기]** 토글과 **[닫기]**.
- **자동 검색(기본)**: 영역을 그리고 손을 떼면 **즉시 Google Lens가 열리고** 선택 화면은 닫힙니다. 보내는 이미지는 잘라 확대한 조각이 아니라 **화면 전체**이며, 선택 영역만 원본 밝기로 남고 바깥은 `0x99000000`으로 어두워집니다(손으로 닫힌 고리를 그렸으면 그 내부, 아니면 외접 사각형). Lens가 주변 맥락까지 함께 봅니다.
- **수동 검색(설정에서 자동 검색 끔)**: 선택 화면 안에서 OCR 후 [취소] [복사] [번역] [검색]. 글자가 없으면 [취소] [검색]만.
- **다국어 OCR**: ML Kit 번들 모델 `text-recognition-korean/japanese/chinese:16.0.1` 세 개를 동시에 돌리고 결과를 고릅니다. 전체 번역에서는 글자 종류로 모델을 골라(한자→중국어, 가나→일본어, 한글→한국어, 라틴·숫자→한 모델만) 겹치는 줄을 하나로 합칩니다. API 키나 OCR 서버 호출은 없습니다.
- **어시스턴트 호출은 앱 화면을 건드리지 않습니다**: 홈 버튼 길게 누르기로 실행되는 `TriggerActivity`는 `taskAffinity=""` + `singleInstance` + `noHistory`로 MainActivity와 다른 태스크에 격리되어 있고, 투명 테마(`Theme.Translucent.NoTitleBar`)에 전환 애니메이션을 끕니다.
- 화면 전체는 RAM에만 유지하고, 수동 모드의 OCR용 조각과 Lens 전송 파일은 쓰고 나면 recycle/2분 뒤 삭제합니다.

## 빌드

JDK 17 / SDK 35 / Gradle 8.9. `gradle assembleRelease`(서명은 `../keystore/keystore.properties` 또는 CI 환경변수) 또는 `ci/build.sh`. GitHub Actions(`Build CircleLens APK`)가 `KEYSTORE_BASE64` 등 4개 Secret으로 Release 서명 APK를 만들어 Artifacts에 올립니다. APK 설치 후 접근성 설정에서 CircleLens를 켜고, 필요하면 Android 13+ 제한된 설정 허용을 켭니다. 빠른 설정 편집에서 타일 추가 또는 앱에서 플로팅 버튼 켜기.

Universal APK 한 파일이며 ABI split/filter는 두지 않습니다(arm64-v8a, armeabi-v7a, x86, x86_64 포함). 번역 엔진의 네이티브 라이브러리(`libtranslate_jni.so`)가 ABI마다 들어가지만, APK 안에서 압축해(`extractNativeLibs=true`) **APK는 약 56MB**입니다(v0.3.2는 약 53MB. 압축을 풀면 약 116MB, 설치는 기기에서 풀립니다). 번역 모델은 APK에 포함되지 않고 처음 번역할 때 언어쌍별로 내려받습니다.

## 릴리스

- `v0.4.1` — versionCode 8. 대기 화면 하단을 두 줄로: 1줄 **[G Google 검색] [🌐 전체 번역] [✕]**, 2줄 **[✨ Gemini에게 물어보기…]** 질문 입력 바. 입력한 질문을 그대로 Gemini 앱으로 전달(설치 시 `ACTION_SEND`, 없으면 클립보드 복사 + `gemini.google.com/app`). 두 줄 모두 내비게이션 바 인셋을 피해 배치.
- `v0.4.0` — versionCode 7. 하단 플로팅 액션 바 제거, 선택 영역만 밝게 남긴 **화면 전체**를 Lens로 전달(크롭 확대 없음), 대기 화면 **[G Google 검색] · [🌐 전체 번역] · [✕]**. ML Kit `translate:17.0.3` 온디바이스 일괄 번역(언어별 모델 자동 다운로드, 원문 위 번역 오버레이, 원문/번역 토글). APK 약 56MB(네이티브 라이브러리 압축).
- `v0.3.2` — versionCode 6. 홈 버튼 길게 누르기(어시스턴트) 호출 시 CircleLens 메인/설정 화면이 앞으로 끌려 올라와 캡처되던 문제 수정(`TriggerActivity` 태스크 분리·투명 테마·비동기 캡처 350ms 지연 후 즉시 종료).
- `v0.3.1` — Release 서명(`CN=CircleLens, O=Plenuen, C=KR`, SHA-256 `e949ac8c…`), versionCode 5. 자동 검색 시 즉시 Lens + 하단 플로팅 액션 바, 한국어·일본어·중국어 OCR 동시 인식. APK 약 53MB.
- `v0.3.0` — versionCode 4. 온디바이스 한국어 OCR과 [취소] [복사] [번역] [검색] 버튼. APK 약 51MB.
- `v0.2.1` — Release 서명 첫 배포(versionCode 3). 같은 서명이라 이후 버전은 덮어쓰기 업데이트가 됩니다.

## 검증 필요

실기기 테스트는 사용자가 직접 합니다. Lens 공유 Activity는 Google 앱 버전에 따라 달라지고, 수신 Activity가 없으면 오류를 표시합니다. 보안 화면은 캡처할 수 없습니다. 가로/세로 선택 위치, 타일 패널 닫힘, OCR 인식률(작은 글씨·기울어진 글씨·일본어·중국어), Lens가 받은 전체 화면에서 선택 영역을 잘 잡는지, 번역 모델 첫 다운로드 시간, 번역 박스 위치·가독성, 검색창 키보드와 내비게이션 바 겹침, 캐시 삭제를 확인해야 합니다. 선택 중에는 화면을 회전하지 않는 것을 권장합니다. 플로팅 버튼은 서비스 재시작 시 꺼집니다.
