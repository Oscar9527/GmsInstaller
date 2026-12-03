package com.gms.installer.data.net

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

internal suspend fun <T> Call.consumeResponse(consume: (Response) -> T): T = coroutineScope {
    val call = this@consumeResponse
    val finished = AtomicBoolean()
    val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!finished.get()) call.cancel()
        }
    }
    try {
        // Keep the scope alive until the callback has closed the response and any output files.
        suspendCoroutine { continuation ->
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    finished.set(true)
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching { response.use(consume) }
                    finished.set(true)
                    continuation.resumeWith(result)
                }
            })
        }
    } finally {
        cancellation.cancel()
    }
}
