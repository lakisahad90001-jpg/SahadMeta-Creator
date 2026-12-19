package com.sahad.metacreator

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class CaptchaSolver {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun solve(bitmap: Bitmap): String? = suspendCancellableCoroutine { cont ->
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { text ->
                val flat = text.text.replace(Regex("[^0-9]"), "")
                val hit = Regex("\\d{6}").find(flat)?.value
                    ?: flat.takeIf { it.length >= 6 }?.take(6)
                if (cont.isActive) cont.resume(hit)
            }
            .addOnFailureListener { if (cont.isActive) cont.resume(null) }
    }

    fun close() = recognizer.close()
}
