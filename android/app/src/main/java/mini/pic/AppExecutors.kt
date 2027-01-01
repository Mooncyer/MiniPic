package mini.pic

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** Process-scoped executor so Activity recreate (e.g. theme/locale change) cannot abort active file operations. */
internal object AppExecutors {
    val fileIo: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MiniPic-file-io")
    }
    private val activeWrites = AtomicInteger(0)

    val hasActiveWrites: Boolean
        get() = activeWrites.get() > 0

    fun submitWrite(task: () -> Unit) {
        activeWrites.incrementAndGet()
        fileIo.execute {
            try {
                task()
            } finally {
                activeWrites.decrementAndGet()
            }
        }
    }
}
