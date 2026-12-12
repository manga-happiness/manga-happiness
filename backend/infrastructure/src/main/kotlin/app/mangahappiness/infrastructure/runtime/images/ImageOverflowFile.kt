package app.mangahappiness.infrastructure.runtime.images

import java.nio.channels.FileChannel
import java.nio.file.Path

/** One operation's overflow file, created by [ImageOverflowStore.create] and private to it. */
class ImageOverflowFile internal constructor(
    val path: Path,
    val channel: FileChannel,
)
