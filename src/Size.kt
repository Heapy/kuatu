package io.heapy.kuatu

import kotlinx.cinterop.*
import platform.Foundation.*
import platform.posix.*

// Match du -sk for a single installation. Never chdir or follow symlinks into another cache.
internal fun allocatedBytes(path: String): Long? = memScoped {
    val argv = allocArray<CPointerVar<ByteVar>>(2)
    argv[0] = path.cstr.ptr
    argv[1] = null
    val tree = fts_open(argv, FTS_PHYSICAL or FTS_NOCHDIR or FTS_XDEV, null) ?: return null
    try {
        val links = mutableSetOf<ULong>()
        var bytes = 0L
        while (true) {
            val item = fts_read(tree)?.pointed ?: break
            when (item.fts_info.toInt()) {
                FTS_D, FTS_SL, FTS_SLNONE -> continue
                FTS_DNR, FTS_NS, FTS_ERR -> return null
            }
            val info = item.fts_statp?.pointed ?: return null
            if (item.fts_info.toInt() == FTS_F && info.st_nlink.toInt() > 1 && !links.add(info.st_ino)) continue
            bytes += info.st_blocks * 512L
        }
        if (errno == 0) bytes else null
    } finally {
        fts_close(tree)
    }
}

internal fun formatSize(bytes: Long): String =
    if (bytes == 0L) "0 KB" else NSByteCountFormatter.stringFromByteCount(bytes, NSByteCountFormatterCountStyleFile)
