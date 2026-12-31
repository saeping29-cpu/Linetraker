# LineTracker 타격 타이밍 v4

가로 화면의 기존 학습 공 판별과 탐지 영역(왼쪽 42%, 위 24%, 오른쪽 58%, 아래 75%)을 유지합니다. 스트라이크존은 왼쪽 45%, 위 41%, 오른쪽 55%, 아래 63%입니다.

## 사용 순서

1. 앱에서 다른 앱 위에 표시 권한과 접근성 서비스를 허용합니다.
2. 화면 캡처를 시작한 다음 게임의 실제 타격 화면으로 이동합니다.
3. 패널의 ‘타격 버튼 위치 설정’을 누르고 게임의 타격 버튼 위치를 한 번 누릅니다. 이때 터치는 설정 창이 받습니다. 표시된 대상 앱이 게임인지 확인합니다.
4. ‘타격 기준 높이’와 ‘타격 반응 지연’을 조정합니다. 반응 지연 기본값 70ms는 가정값이며 기기에서 측정한 값이 아닙니다.
5. 자동 스윙을 켭니다. 접근성 서비스에서 대상 게임을 확인할 수 없으면 활성화되지 않습니다. 화면을 바꾸거나 추적을 정지하면 자동 타격이 해제됩니다.

타격 후 게임에 빠름·늦음 표시가 있으면 패널의 빠름·맞음·늦음 버튼으로 최근 요청을 한 번 평가할 수 있습니다. 빠름은 지연 보정값을 5ms 줄이고 늦음은 5ms 늘립니다. 게임의 실제 판정을 앱이 자동으로 읽지는 않습니다.

## 타이밍

최근 실제 관측 좌표로 속도와 궤적의 일관성을 계산하고, 기준 높이에 도달할 시각에서 설정한 지연을 뺀 시점에 터치를 요청합니다. 이 계산은 내부 타이밍에만 사용하며 화면의 공 표시는 관측 좌표입니다. 존 밖, 오래된 관측, 과도하게 늦은 요청은 건너뜁니다. 한 투구에서 한 번만 요청하며 다음 투구는 관측 공백 후 다시 판별합니다.

게임의 입력 처리 지연과 캡처 지연, 판별 오차는 기기와 게임에 따라 다릅니다. 70ms를 정확한 값으로 간주하지 마세요. 접근성의 터치 완료는 게임의 타격 성공을 뜻하지 않습니다. 실기기에서 결과를 확인하고 기준 높이와 반응 지연을 조정해야 합니다.

서비스 종료 시 Android 10 이상에서는 Download/LineTracker에 SwingTiming_*.jsonl 진단 기록을 저장합니다. dispatch는 터치 요청, gesture_completed는 제스처 전달 완료, late_skip은 늦어 건너뛴 경우입니다. 실제 타격 판정은 기록되지 않습니다.

## 검증

GitHub Actions에서 SwingTimingModelTest와 Android debug 빌드를 실행합니다. 실기기의 게임 성공률은 별도 검증이 필요합니다.

## 참고 자료

- https://developer.android.com/reference/android/accessibilityservice/AccessibilityService
- https://developer.android.com/reference/android/media/ImageReader
- https://developer.android.com/reference/android/os/Handler
- https://developer.android.com/media/grow/media-projection
- https://docs.opencv.org/4.x/d4/dee/tutorial_optical_flow.html
