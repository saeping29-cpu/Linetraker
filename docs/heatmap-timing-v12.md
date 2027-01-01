# v12 공 추적과 타이밍

- 확정된 공 주변 3×3 점수 맵의 중심을 계산합니다. 이웃 점수가 너무 높거나 값이 유효하지 않으면 기존 중심을 사용합니다. 이동은 축당 0.75 격자 이내입니다.
- 후보 연결에 실제 프레임 간격으로 구한 위치 잔차를 약하게 반영합니다. 기존 방향·속도 조건은 유지합니다.
- 가속 모델은 기존 조건을 만족할 때 사용합니다. 최근 두 점을 제외한 검증에서 선형 모델이 뚜렷하게 좋을 때만 ETA를 최대 4ms 조정합니다.
- 이미지 시각이 단조 시계와 맞는지 세 번 확인한 뒤 사용합니다. 확인되지 않으면 획득 시각을 사용합니다. 프레임이 오래되면 기존 입력 만료 조건이 적용됩니다.
- 기존 결과 수집과 수동 타이밍 피드백, 최신 이미지 획득, 잔상·크기 추정은 유지합니다. 모델은 기존 숲 모델입니다. 별도 TrackNet 신경망을 학습하거나 탑재하지 않았습니다.

## 기록 비교

제공된 LineTracker_1798725316647.jsonl의 관측 좌표를 동일하게 재생했습니다. 설정은 고정 점수 0.75, 고정 존, 동일 좌표이며 실제 공 정답이나 게임 판정은 사용하지 않았습니다. 로그에서 보간할 수 있는 통과 10개 중 두 버전이 비교 가능한 예측은 4개였습니다. 공통 표본의 시간 평균 절대 오차는 v11과 v12 모두 43.6ms, x 오차는 모두 5.2 격자 단위였습니다. 작은 표본이며 검출기 변경 효과나 실제 타격 성공률을 나타내지 않습니다.

```sh
python3 tools/prepare_recorded_forecasts.py input.jsonl > /tmp/frames.tsv
# 각 버전의 PitchForecastModel, RobustLineFit, ApproachTiming, BallStreak와
# RecordedForecastReplay.java를 같은 클래스 경로에 컴파일합니다.
# 각 버전에서 RecordedForecastReplay /tmp/frames.tsv 실행 결과를 저장합니다.
python3 tools/compare_recorded_forecasts.py input.jsonl old.tsv new.tsv
python3 tools/analyze_swing_latency.py SwingTiming.jsonl
```

제공된 SwingTiming 로그의 터치 전송 시 프레임 나이 중앙값은 33ms, Android 제스처 완료 콜백은 30ms였습니다. 콜백은 게임의 실제 타격 시각을 의미하지 않습니다.

## 참고

- WASB: https://papers.bmvc2023.org/0310.pdf
- TrackNet: https://ieeexplore.ieee.org/document/8909871/
- Android ImageReader: https://developer.android.com/reference/android/media/ImageReader
- Android AccessibilityService: https://developer.android.com/reference/android/accessibilityservice/AccessibilityService
- 영상 참고: https://www.youtube.com/watch?v=9pWqufeiRy4
  브라우저에서 시작 화면만 확인했습니다. 영상 재생 스트림이 준비되지 않아 프레임 단위 비교는 제공된 녹화로 진행했습니다.
