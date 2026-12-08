# CircleLens 0.1
Android 11+ 실험용. 빠른 설정 타일 또는 플로팅 버튼 → 화면 캡처 → 자유곡선/드래그의 외접 사각형 선택 → 검색 버튼 → Google Lens. 화면 전체는 RAM에만 유지하고 선택 영역만 캐시에 저장합니다. 2분 후 삭제를 시도하며 프로세스가 종료되면 다음 캡처/서비스 연결 시 정리합니다. 설정 화면에서 수동 삭제 가능. 검색 종료 시점은 외부 앱이 알려주지 않아 정확히 감지하지 않습니다. Google 검색 기록은 별개입니다.

## 빌드
Android Studio에서 프로젝트 폴더 열기, JDK 17 / SDK 35 / Gradle 8.9 사용. Build APK 또는 `gradle assembleDebug`. GitHub 저장소에 숨김 폴더 포함 전체 파일을 올리면 Actions > Build CircleLens APK > Artifacts에서 APK를 받을 수 있습니다. APK 설치 후 접근성 설정에서 CircleLens 켜기. Android 13+ 제한된 설정 허용이 필요할 수 있습니다. 빠른 설정 편집에서 타일 추가. 또는 앱에서 플로팅 버튼 켜기.

## 검증 필요
실제 빌드 및 실기기 테스트 미실시. Lens 공유 Activity는 Google 앱 버전에 따라 달라집니다. Lens 수신 Activity가 없으면 오류 표시. 보안 화면 캡처 불가. 가로/세로 각각 선택 위치, 타일 패널 닫힘, Lens 수신 및 캐시 삭제 확인 필요. 선택 중 회전하지 않는 것을 권장합니다. 플로팅 버튼은 서비스 재시작 시 꺼집니다.
