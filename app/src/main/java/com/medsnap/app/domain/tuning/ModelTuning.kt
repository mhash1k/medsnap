package com.medsnap.app.domain.tuning

/**
 * Photo-scan settings the owner can change in Settings > Model settings. Defaults are the values tested on the
 * group photos; [detectConfidence] null means "use the value shipped with the model" (model_meta.json).
 */
data class ModelTuning(
    val detectConfidence: Double? = null,
    val overlapIou: Double = 0.50,
    val zoomEnabled: Boolean = true,
    val zoomStripShare: Double = 0.60,
    val zoomBelow: Double = 0.60,
    val modelAloneMin: Double = 0.50,
    val agreeMargin: Double = 0.12,
    val inStockOnly: Boolean = true,
    val knownPhotos: Boolean = true,
    val maxPhotoSide: Int = 2400,
) {
    companion object {
        val DEFAULT = ModelTuning()
    }
}
