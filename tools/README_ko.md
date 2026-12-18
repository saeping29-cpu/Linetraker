# 판독 검증

앱에서 녹화를 시작하고 정지하면 탐지 영역 MP4와 같은 이름의 JSONL 진단 기록을 저장합니다.
Android 10 이상에서 영상은 Movies/LineTracker, 진단은 Download/LineTracker에 저장됩니다.
이전 Android에서는 앱 전용 Movies 및 Documents 폴더를 사용합니다.
녹화 도중 탐지 범위를 변경하면 녹화를 종료합니다.

진단의 t_ms는 첫 제출 프레임 기준 경과 시간입니다. 인코더가 프레임을 버리면 영상과 로그가 완전히 일치하지 않을 수 있습니다. 시간 허용 오차를 확인하세요.
x와 y는 녹화 영역 내 정규화 좌표입니다. predicted=true는 실제 검출과 구분되는 예측입니다.

## PC에서 평가하기

Python 3, FFmpeg의 ffprobe, opencv-python이 필요합니다.

```sh
python -m pip install opencv-python
python tools/evaluate_tracking.py annotate clip.mp4 labels.json
python tools/evaluate_tracking.py score clip.mp4 labels.json clip.jsonl
```

주석 창에서 실제 공을 클릭하면 다음 프레임으로 이동합니다.
공이 없는 프레임은 b, 건너뛰기는 n, 이전은 p, 저장은 s, 종료는 q입니다.
정답을 모르는 프레임은 건너뛰세요. 표시하지 않은 프레임은 평가에서 제외합니다.

score는 실제 검출의 정밀도와 재현율을 계산합니다. 예측만 있는 경우는 별도로 집계합니다.
기본 위치 허용 오차는 8픽셀, 시간 허용 오차는 40ms입니다.
`--radius-px`와 `--tolerance-ms`로 조정할 수 있습니다.
시간이 맞지 않는 정답은 unmatched_labels로 표시하고 점수에서 제외합니다.
버전 비교에는 동일 영상과 동일 정답 좌표가 필요합니다. 앱 실시간 로그만으로 서로 다른 플레이를 직접 비교하면 결과가 달라질 수 있습니다.
