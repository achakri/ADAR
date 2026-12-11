@file:OptIn(kotlinx.cinterop.BetaInteropApi::class, kotlinx.cinterop.ExperimentalForeignApi::class)

package io.github.achakri.adar.sample

import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.dataUsingEncoding
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

actual fun httpTransport(url: String): BackendTransport = BackendTransport { body, headers ->
    val request = NSMutableURLRequest(uRL = checkNotNull(NSURL.URLWithString(url)) { "Bad URL" })
    request.setHTTPMethod("POST")
    request.setHTTPBody((body as NSString).dataUsingEncoding(NSUTF8StringEncoding))
    headers.forEach { (name, value) -> request.setValue(value, forHTTPHeaderField = name) }
    suspendCancellableCoroutine { continuation ->
        val task = NSURLSession.sharedSession.dataTaskWithRequest(request) { data: NSData?, response, error ->
            val status = (response as? NSHTTPURLResponse)?.statusCode
            if (error != null || status == null) {
                continuation.resumeWithException(IllegalStateException("backend unreachable"))
            } else {
                val text = data?.let { NSString.create(it, NSUTF8StringEncoding) as String? }
                continuation.resume(BackendResponse(status.toInt(), text.orEmpty()))
            }
        }
        continuation.invokeOnCancellation { task.cancel() }
        task.resume()
    }
}
