package com.example.simpleyolo.ui

import com.example.simpleyolo.detector.Detection

data class RenderFrame(
    val detections: List<Detection>,
    val imageWidth: Int,
    val imageHeight: Int,
    val debugText: String = ""
)
