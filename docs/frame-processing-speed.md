# Frame processing speed

The detector keeps the 152 × 275 observation grid, model, selection thresholds, forecast and one-second cropped-image history. The two wider Gaussian scales are now computed on a half-size image and resized to the observation grid. This is an approximation and may change candidate scores near boundaries. The two preceding grayscale arrays are cached to avoid repeated color conversion. Descriptor indexing and median selection were optimized and checked against the original implementation.

The control panel reports processed FPS and average analysis time per processed frame. Blur and candidate times are included in analysis time. Recording time is reported separately when measurable. These are averages over all processed frames in the last interval, including blocked frames.

A desktop OpenCV 4.10 native comparison measured about 2.1× for the four-scale blur stage alone. In an offline comparison of 181 labeled visible frames, the highest-scoring candidate was within 10 detector pixels of the label in 180 frames for each method. This experiment uses a desktop native preprocessing approximation and does not measure Android end-to-end FPS, tracking accuracy, or swing accuracy. Test on the target tablet and review any changed detections.

Run the descriptor parity test with the frame model tests in the Android workflow. The golden fingerprint covers image edges and missing history.
