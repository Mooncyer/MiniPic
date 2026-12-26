package mini.pic

import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Process-scoped executor so Activity recreate (e.g. theme change) cannot abort active file operations. */
internal object AppExecutors {
    val fileIo: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MiniPic-file-io")
    }
}
