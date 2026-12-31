# Frame model reproduction
Use Python 3, OpenCV, NumPy and scikit-learn. Provide the two original video files and associated label JSONs in LT_DATA_DIR. The 320x576 recording was saved under 1000010673.mp4 but is identical in byte size, dimensions, duration and frame count to the video recorded under 1000010634.mp4 in the labels. Keep filenames as in probe.py.

    export LT_DATA_DIR=/path/to/videos
    export LT_WORK_DIR=/path/to/scratch
    mkdir -p "$LT_WORK_DIR"
    python tools/frame_training/probe.py land
    python tools/frame_training/probe.py crop
    python tools/frame_training/train.py
    python tools/frame_training/train2.py
    python tools/frame_training/export.py "$LT_WORK_DIR/model2.pkl" app/src/main/assets/ball_frame_v6.bin.gz

The training scripts split by time before training (land <62 s, crop <47 s). The remaining periods are development evaluation videos, including threshold selection. The original label coordinates can be imprecise. Do not interpret these results as a device-level accuracy guarantee. Run on independent recordings with verified ball coordinates for a final accuracy estimate.
    python tools/frame_training/camera_reference.py app/src/main/assets/ball_scene_v6.bin
