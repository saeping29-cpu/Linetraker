# v22 움직임 및 TTC 실험

v22 다중 후보는 현재 프레임에 여러 이전 경로를 연결하고, 움직임 히트맵에서 추가 후보를 제안합니다.
히트맵은 세 프레임의 밝기 차이와 공간 대비를 사용하는 수작업 방식입니다.
TrackNetV4 신경망, 학습 가중치, 실제 게임 판정 모델은 포함하지 않습니다.

v22 다중 후보 + TTC는 관측된 기준선 통과 오차를 구간별로 누적하고
예상 오차가 ±20ms 안에 들어올 가능성이 높은 시각으로 제한적으로 보정합니다.
보정 데이터는 세션에만 유지됩니다. 타격 성공과 동일한 지표가 아닙니다.
기존 버전은 시작 화면에서 선택할 수 있습니다.

## 가상 시험
AdaptiveFlightSimulation 45731982 700 40 43 및 928154761 1000 40 43.
40은 v21 기준, 41은 다중 후보, 42는 TTC, 43은 조합입니다.
후보 좌표 시뮬레이션에서는 픽셀 히트맵의 효과가 포함되지 않습니다.

## 라벨 영상 재생
FFmpeg, Python의 numpy 및 scipy가 필요합니다.
`python tools/prepare_temporal_replay.py VIDEO LABELS land --all > replay.bin`
`java -cp CLASSES com.example.linetracker.MotionPixelReplay app/src/main/assets/ball_frame_v6.dat < replay.bin`
land는 960×540 원본 좌표계를 가정합니다. 다른 좌표계는 준비 스크립트의 변환을 확인하세요.
고정 스트라이크존과 근사 영상 전처리를 사용합니다. 위치 오차 10 ROI 픽셀 이내를 일치로 집계합니다.
라벨은 평가에만 사용됩니다. 실제 Android OpenCV 처리와 기기 지연은 별도 검증이 필요합니다.
