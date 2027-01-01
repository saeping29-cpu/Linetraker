# 다영상 신경망 실험

기존 위치 라벨 영상 2개의 시간상 앞부분과 ROI 녹화 및 로그 3쌍을 사용했다.
로그의 관측 좌표를 영상과 시간 정렬한 뒤 연속 궤적과 영상의 밝기 및 움직임을
확인해 약한 라벨을 만들었다. 로그는 정답으로 간주하지 않는다. 일부 구간은
표본 화면을 확인해 제외했다. 약한 라벨의 가중치는 0.25다.
사용자 영상과 로그, 학습용 패치는 저장소에 포함하지 않는다.

추가 영상의 구간별 시간 보정값은 20, 0, 40ms였다. 실행 예시는 아래와 같다.

```sh
python tools/neural_patch/prepare_multivideo.py VIDEO_A LOG_A 20 2,9,10,13,20,22 A.npz
python tools/neural_patch/prepare_multivideo.py VIDEO_B LOG_B 0 3 B.npz
python tools/neural_patch/prepare_multivideo.py VIDEO_C LOG_C 40 5,6,8,12 C.npz
python tools/neural_patch/train.py --data LAND_PREFIX.npz PORT_PREFIX.npz A.npz B.npz C.npz --out model.bin
base64 model.bin > app/src/main/assets/neural_patch_v1.b64
```

기존 라벨의 패치는 prepare.py로 만든 후 split.py로 가로 350, 세로 1100 프레임
미만만 학습에 사용한다. 영상 좌표계와 해상도가 같아야 한다.
추가 3쌍에서 각각 138, 53, 71개 프레임을 약한 라벨로 채택했다.

같은 고정 존의 오프라인 재생에서 학습 구간 뒤 세로 영상은 v22 50/72 일치와
오탐 2, v23 49/72와 오탐 3, v24 49/72와 오탐 3이었다. 가로 영상의 분리 구간은
세 버전 모두 0/25였다. 낮은 영상 표본 빈도와 고정 존 등의 제약이 있다.
이 결과는 실제 Android FPS 또는 게임 타격 성공률을 측정하지 않는다.
v24는 개선을 입증하지 못한 실험 모드다. v22 비교 모드와 기존 기본 설정을 유지한다.
