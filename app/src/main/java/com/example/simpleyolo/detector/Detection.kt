package com.example.simpleyolo.detector

import android.graphics.RectF

/**
 * Un objet détecté par le modèle.
 * [rect] : coordonnées en pixels dans l'espace de l'image (pas de l'écran).
 */
data class Detection(
    val rect: RectF,
    val label: String,
    val confidence: Float
)
