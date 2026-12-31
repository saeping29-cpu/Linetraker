package com.example.linetracker;

/** Validate the actual last row, including buffers that omit the final row padding. */
final class FrameInputLayout {
    static boolean fits(int width,int height,int pixelStride,int rowStride,int available) {
        if(width<=0 || height<=0 || pixelStride!=4 || rowStride<4L*width || available<0) return false;
        long required=(height-1L)*rowStride+4L*width;
        return required<=available;
    }
}
