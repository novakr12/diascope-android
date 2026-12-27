package io.github.novakr12.diascope

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Process
import android.os.StrictMode
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

private const val MB = 1024 * 1024
private const val THREADS = 4

class DiascopeApp : Application() {
    private val limit by lazy {
        getSystemService(ActivityManager::class.java).memoryClass.div(6).coerceIn(24, 64) * MB
    }

    val thumbnails by lazy {
        val workers = Executors.newFixedThreadPool(THREADS) { work ->
            Thread {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT + Process.THREAD_PRIORITY_LESS_FAVORABLE)
                work.run()
            }
        }
        Thumbnails(limit, workers, ContextCompat.getMainExecutor(this))
    }

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build())
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder().detectLeakedClosableObjects().detectActivityLeaks().penaltyLog().build()
            )
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) thumbnails.trimTo(0)
        else if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) thumbnails.trimTo(limit / 4)
    }
}
