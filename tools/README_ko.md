# 판독 검증

앱에서 녹화를 시작하고 정지하면 탐지 영역 MP4와 같은 이름의 JSONL 진단 기록을 저장합니다.
Android 10 이상에서 영상은 Movies/LineTracker, 진단은 Download/LineTracker에 저장됩니다.
이전 Android에서는 앱 전용 Movies 및 Documents 폴더를 사용합니다.
녹화 도중 탐지 범위를 변경하면 녹화를 종료합니다.

진단의 t_ms는 첫 제출 프레임 기준 경과 시간입니다. 인코더가 프레임을 버리면 영상과 로그가 완전히 일치하지 않을 수 있습니다. 시간 허용 오차를 확인하세요.
x와 y는 녹화 영역 내 정규화 좌표입니다. 이 분석 버전은 표시 위치를 현재 프레임에서만 가져오고 예측 좌표를 기록하지 않습니다. 예전 로그에만 predicted=true 행이 있을 수 있습니다.

## PC에서 평가하기

Python 3, FFmpeg의 ffprobe, opencv-python이 필요합니다.

```sh
python -m pip install opencv-python
python tools/evaluate_tracking.py annotate clip.mp4 labels.json
python tools/evaluate_tracking.py score clip.mp4 labels.json clip.jsonl
```

주석 창에서 실제 공을 클릭하면 다음 프레임으로 이동합니다.
공이 없는 프레임은 b, 공이 가려져 판독 불가능한 프레임은 u, 건너뛰기는 n,
이전은 p, 저장은 s, 종료는 q입니다. 정답을 모르는 프레임은 건너뛰세요.
표시하지 않은 프레임은 평가에서 제외합니다.

현재 프레임 분석 로그에는 `analysis_status`, 밝은 영역 및 로컬 밝기 피크의 원시 개수,
필터별 탈락 수, 후보의 위치·발견 경로·탈락 이유가 기록됩니다.
`NO_BRIGHT_COMPONENT`는 후보 자체가 만들어지지 않은 경우,
`CANDIDATES_REJECTED`는 후보가 만들어졌지만 필터에서 모두 탈락한 경우입니다.
`CURRENT_FRAME_CANDIDATE`는 현재 프레임에서 후보 위치를 표시한 경우입니다.
이 모드에서는 궤적 예측 좌표와 자동 스윙 판정을 사용하지 않습니다.
큰 영역과 길쭉한 밝은 영역은 유니폼 또는 UI 후보로 빠르게 탈락시킵니다.
다만 작은 유니폼 조각이 공처럼 보이는 장면이나 공이 유니폼과 같은 밝기로 완전히 붙은 장면은
현재 색상·윤곽만으로 확정할 수 없으므로 `candidates_detail`의 탈락 사유와 영상 프레임을 함께 확인해야 합니다.

score는 실제 검출의 정밀도와 재현율을 계산하고 후보 생성 실패와 필터 탈락을 구분합니다.
예측만 있는 경우는 별도로 집계합니다.
기본 위치 허용 오차는 8픽셀, 시간 허용 오차는 40ms입니다.
`--radius-px`와 `--tolerance-ms`로 조정할 수 있습니다.
시간이 맞지 않는 정답은 unmatched_labels로 표시하고 점수에서 제외합니다.
버전 비교에는 동일 영상과 동일 정답 좌표가 필요합니다. 앱 실시간 로그만으로 서로 다른 플레이를 직접 비교하면 결과가 달라질 수 있습니다.
