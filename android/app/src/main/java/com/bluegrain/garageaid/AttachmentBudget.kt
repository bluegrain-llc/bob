package com.bluegrain.garageaid

/** A local file problem must not change provider availability or replay a request. */
internal class AttachmentPreparationException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal fun videoAttachmentFrameLimit(photos: Int, pdfPages: Int, videos: Int): Int {
    require(photos >= 0 && pdfPages >= 0 && videos >= 0)
    val remaining = 12 - photos - pdfPages
    if (remaining < videos) throw AttachmentPreparationException("Send fewer files (12 images/pages total)")
    return if (videos == 0) 12 else remaining / videos
}
