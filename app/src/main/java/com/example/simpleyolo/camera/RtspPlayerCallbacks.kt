package com.example.simpleyolo.camera

import android.graphics.Bitmap

data class RtspPlayerCallbacks(
    val onFrame: (Bitmap) -> Unit,
    val onStatus: (RtspStatus) -> Unit = {},
    val onError: (String) -> Unit = {}
)
