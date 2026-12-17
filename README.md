# Ball Tracker (LineTracker v1.0)

## 포함된 파일 구조
- `app/build.gradle.kts`: OpenCV Android SDK (`org.opencv:opencv:4.10.0`) 및 Android SDK 35 설정
- `app/src/main/AndroidManifest.xml`: `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `BIND_ACCESSIBILITY_SERVICE` 권한 선언
- `app/src/main/res/xml/accessibility_service_config.xml`: 제스처 디스패치(`canPerformGestures="true"`) 설정
- `app/src/main/java/com/example/linetracker/`
  - `MainActivity.kt`: 권한 2종(오버레이/접근성) 안내 및 `MediaProjection` 실행 런처
  - `CaptureAndTrackService.kt`: 포그라운드 화면 캡처 루프 및 오버레이/자동 스윙 연동
  - `BallTrackerEngine.kt`: ROI 크롭, Frame Differencing, HSV 흰색 필터, 궤적 외삽 기반 스트라이크/볼 판정
  - `BallOverlayHudView.kt`: ROI/스트라이크 존 가이드 + 공 위치에 초록색(STRIKE)/빨간색(BALL) 실시간 오버레이 렌더링
  - `FloatingControlPanelView.kt`: 우측 상단 드래그 가능 컨트롤 창 (START/STOP, Swing Y-Threshold, Delay(ms), Auto-Swing 토글)
  - `AutoSwingAccessibilityService.kt`: 스트라이크 판정 및 임계점 도달 시 타격 좌표 자동 탭 실행
