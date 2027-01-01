# v23 patch neural network

A small 243→32→16→1 MLP rescoring candidate locations using 9×9 grayscale
patches from the current and two earlier frames. It does not implement
TrackNetV4 or infer a game strike label. The existing detector remains the
source of candidate locations. Missing history or model load errors fall
back to the existing detector. Only v23 experimental mode enables it.

The bundled model was trained on chronological prefixes of two user-labeled
videos (landscape frame <350, portrait frame <1100). The rest was held out.
The video and annotations are not included. Training needs Python, NumPy,
SciPy and FFmpeg. Use authorized local videos and their matching labels.

Run `prepare.py VIDEO LABELS land OUTPUT.npz` (960×540 layout) or use
`portrait` for the full-frame portrait layout, then `split.py INPUT CUT
OUTPUT`. Run `train.py --data LAND_PREFIX PORT_PREFIX --out MODEL.bin`
with `OPENBLAS_NUM_THREADS=1`. Export with `base64 -w 76 MODEL.bin`.
The held-out video and prefix tests use `NeuralPixelReplay` and
`prepare_temporal_replay.py`. The fixed zone, approximate image pipeline
and 10-pixel tolerance limit these results.
