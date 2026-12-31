package com.hunter.screentranslator.api

import kotlinx.coroutines.asContextElement
import okhttp3.Call
import okhttp3.Interceptor
import java.io.IOException

/** One dialogue page. Synchronous OkHttp calls run on the caller's coroutine thread.
 * Track through body consumption, including retries, without cancelling shared client traffic. */
internal class GameRequest(private val secondaryCaption: Boolean = false) {
    @Volatile private var cancelled = false
    private var call: Call? = null
    fun context() = active.asContextElement(this)

    @Synchronized private fun track(next: Call) {
        if (cancelled) throw IOException("对白已切换")
        call = next
    }

    fun cancel() {
        val previous = synchronized(this) {
            cancelled = true
            call.also { call = null }
        }
        previous?.cancel()
    }

    companion object {
        private val active = ThreadLocal<GameRequest?>()
        fun cancelledOnThisThread() = active.get()?.cancelled == true
        fun secondaryCaptionOnThisThread() = active.get()?.secondaryCaption == true
        val interceptor = Interceptor { chain ->
            active.get()?.track(chain.call())
            chain.proceed(chain.request())
        }
    }
}
