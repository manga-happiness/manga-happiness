package app.mangahappiness.application.services

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ImageInspection
import app.mangahappiness.application.models.ImageWriteResult
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.models.RealTimeImageSource
import app.mangahappiness.application.models.ServedImageEncoding
import app.mangahappiness.application.ports.ImageInspector
import app.mangahappiness.application.ports.RealTimeConversionFiles
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOrigin
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import app.mangahappiness.domain.services.ImageEncodingBusinessService
import app.mangahappiness.domain.services.RealTimeConversionBusinessService
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Serves chapter images in the encoding the real-time conversion rules give them, for the web reader
 * and the reading API, without ever keeping a converted image.
 *
 * - The effective rule of a consumer and an origin is the domain's
 *   ([RealTimeConversionBusinessService.effective]) over a snapshot of the saved rules held in memory
 *   until [invalidate]; loading a snapshot also applies the saved limit of simultaneous conversions
 *   (held to the processors) to the slots, without a restart.
 * - The encoding of each image is [ImageEncodingBusinessService.writeAs]'s. A downloaded image is
 *   decided from its manifest entry (type and size); its animation is read from its header only when
 *   it can change the decision (a GIF, WebP or PNG the rule would convert) and is remembered by
 *   checksum, which addresses the content, in a bounded cache. An AVIF counts as still until the
 *   image engine finds it animated while converting it, which is remembered too.
 * - An image the rule keeps is served as it is, without the image engine or any file.
 * - An image to convert takes a slot ([ConversionSlots], in order of arrival, waiting interruptibly),
 *   is copied to a new file of [files] (a downloaded image once it has the slot, an online one before
 *   waiting, so the runner transfer never waits for a slot) and is written by [writer] next to it.
 *   The slot is returned as soon as the conversion ends, not when the client finishes reading. The
 *   files are deleted when the served content is closed, and at once on a failure or a cancellation.
 * - A failure (of the engine, of its answer, of the conversion files, or a source above
 *   [MAX_SOURCE_BYTES]) serves the original with its real type and logs one `WARN` with the code,
 *   the consumer and the origin, at most once per image in [WARNING_WINDOW_MILLIS] (for
 *   [WARNING_KEYS] images). Successful conversions log nothing, and no line names a path.
 * - Cancellation is the thread's interruption (the routes wait with `runInterruptible`): the wait
 *   for a slot and the engine stop, the files are deleted and [InterruptedException] is thrown.
 */
class RealTimeImageConversion(
    private val store: RealTimeConversionStore,
    private val writer: ImageEncodingWriter,
    private val inspector: ImageInspector,
    private val files: RealTimeConversionFiles,
    private val log: WorkLog,
    private val processors: () -> Int = { Runtime.getRuntime().availableProcessors() },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Snapshot(
        val rules: List<RealTimeConversionRule>,
    )

    /** How a conversion ended, decided while it held its slot. */
    private sealed interface Outcome {
        class Converted(
            val content: ReaderImageContent,
        ) : Outcome

        /** The image engine found the image animated: served as it is. */
        data object Kept : Outcome

        class Failed(
            val code: String,
        ) : Outcome

        /** The stored image no longer validates. */
        data object Expired : Outcome
    }

    /** A failure to write a conversion file, told apart from a failure to read the source. */
    private class WriteFailure(
        val failure: IOException,
    ) : IOException(failure)

    private val slots =
        ConversionSlots(
            RealTimeConversionBusinessService.slotsInForce(RealTimeConversionBusinessService.DEFAULT_SLOTS, processors()),
        )
    private val snapshot = AtomicReference<Snapshot?>()
    private val generation = AtomicLong()
    private val loading = Any()
    private val animations =
        object : LinkedHashMap<String, Boolean>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > ANIMATION_CACHE
        }
    private val warnings =
        object : LinkedHashMap<String, Long>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > WARNING_KEYS
        }

    /** The limit of simultaneous conversions in force: the saved one, held to the processors. */
    val slotLimit: Int
        get() {
            snapshot()
            return slots.limit
        }

    /** Conversions running now. */
    val running: Int get() = slots.held

    /** Conversions waiting for a slot now. */
    val waiting: Int get() = slots.waiting

    /**
     * Drops the snapshot of the rules: the next call reads them, and the limit, from the store again.
     * Called once the rules or the limit are saved.
     */
    fun invalidate() {
        generation.incrementAndGet()
        snapshot.set(null)
    }

    /**
     * A fingerprint of what decides how images of [origin] are served to [consumer]: empty when they
     * are served as stored (no effective rule, or "Não converter"), else a short hash of the effective
     * rule's target (encoding and filter). It changes with that target only, never with the limit of
     * simultaneous conversions or with rules that do not decide the pair, so a reading id built on it
     * changes exactly when the served encodings may.
     */
    fun fingerprint(
        consumer: ImageConsumer,
        origin: ImageOrigin,
    ): String {
        val target = target(consumer, origin) ?: return ""
        val text = "v1\u0000${ServedImageEncoding.token(target.encoding)}\u0000${ImageConversionTarget.sourcesText(target.sources)}"
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8))
        return HexFormat.of().formatHex(digest).take(FINGERPRINT_LENGTH)
    }

    /**
     * How the downloaded image of [source] is served to [consumer], without converting it: the type
     * to list and the token for the ETag and the reading API version. Reads at most the image's
     * header, only when its animation can change the decision and is not remembered yet.
     */
    fun announce(
        consumer: ImageConsumer,
        source: RealTimeImageSource.Downloaded,
    ): ServedImageEncoding {
        val target = target(consumer, ImageOrigin.DOWNLOADED)
        val encoding = if (target == null) ImageEncoding.Keep else decide(target, source)
        return ServedImageEncoding.of(encoding, source.image.contentType)
    }

    /**
     * Serves the image of [source] to [consumer]: as it is when the effective rule keeps it, else
     * converted (with the new type, its length and [ReaderImageContent.encodingToken]), or as it is
     * after a failure. Null when a downloaded image no longer validates. Closing the content deletes
     * its conversion files. Throws [InterruptedException] when the thread is interrupted while it
     * waits for a slot or converts; content made meanwhile for a caller that left is closed first.
     */
    @Throws(InterruptedException::class)
    fun serve(
        consumer: ImageConsumer,
        source: RealTimeImageSource,
    ): ReaderImageContent? {
        val served =
            when (source) {
                is RealTimeImageSource.Downloaded -> downloaded(consumer, source)
                is RealTimeImageSource.Online -> online(consumer, source)
            }
        // A caller that left never reads the image: its files go now, not at the next startup.
        if (served != null && Thread.currentThread().isInterrupted) {
            served.close()
            Thread.interrupted()
            throw InterruptedException()
        }
        return served
    }

    private fun downloaded(
        consumer: ImageConsumer,
        source: RealTimeImageSource.Downloaded,
    ): ReaderImageContent? {
        val target = target(consumer, ImageOrigin.DOWNLOADED) ?: return source.open()
        if (decide(target, source) == ImageEncoding.Keep) return source.open()
        val checksum = source.image.checksum
        return when (val outcome = slots.holding { convert(source, target) }) {
            is Outcome.Converted -> {
                outcome.content
            }

            Outcome.Expired -> {
                null
            }

            Outcome.Kept -> {
                remember(checksum, true)
                source.open()
            }

            is Outcome.Failed -> {
                warn(outcome.code, consumer, ImageOrigin.DOWNLOADED, target, "downloaded:$checksum", checksum)
                source.open()
            }
        }
    }

    /** Copies a stored image and writes it for [target]; runs holding a slot. */
    private fun convert(
        source: RealTimeImageSource.Downloaded,
        target: ImageConversionTarget,
    ): Outcome {
        val content = source.open() ?: return Outcome.Expired
        val copy =
            content.use {
                val length = it.contentLength
                if (length != null && length > MAX_SOURCE_BYTES) return Outcome.Failed(SOURCE_TOO_LARGE)
                val extension = ServedImageEncoding.format(source.image.contentType)?.extension ?: UNKNOWN_EXTENSION
                val file =
                    try {
                        files.create(extension)
                    } catch (_: IOException) {
                        return Outcome.Failed(FILES_FAILED)
                    }
                val complete =
                    try {
                        copyInto(file, ByteArray(0), it.input)
                    } catch (failure: Throwable) {
                        files.discard(file)
                        if (failure is WriteFailure) return Outcome.Failed(FILES_FAILED)
                        throw failure
                    }
                if (!complete) {
                    files.discard(file)
                    return Outcome.Failed(SOURCE_TOO_LARGE)
                }
                file
            }
        val outcome = write(copy, target, source.image.checksum)
        // Only a converted image keeps its files, until its content is closed.
        if (outcome !is Outcome.Converted) files.discard(copy)
        return outcome
    }

    private fun online(
        consumer: ImageConsumer,
        source: RealTimeImageSource.Online,
    ): ReaderImageContent {
        val content = source.content
        val target = target(consumer, ImageOrigin.ONLINE) ?: return content
        val key = "online:${source.key}"
        val head =
            try {
                content.input.readNBytes(PEEK_BYTES)
            } catch (failure: Throwable) {
                abort(content)
                throw failure
            }

        fun original() = content.copy(input = SequenceInputStream(ByteArrayInputStream(head), content.input))

        // Null when the header is cut inside the bytes peeked: the writer reads the whole copy instead.
        val inspection: ImageInspection? =
            try {
                inspector.inspect(ByteArrayInputStream(head)) ?: return original()
            } catch (_: IOException) {
                null
            }
        if (inspection != null && kept(inspection, target)) return original()
        val extension = (inspection?.format ?: ServedImageEncoding.format(content.contentType))?.extension ?: UNKNOWN_EXTENSION
        val copy =
            try {
                files.create(extension)
            } catch (_: IOException) {
                warn(FILES_FAILED, consumer, ImageOrigin.ONLINE, target, key, null)
                return original()
            }
        val complete =
            try {
                copyInto(copy, head, content.input)
            } catch (failure: Throwable) {
                // The bytes read go with the copy: the transfer fails as it would have unconverted.
                files.discard(copy)
                abort(content)
                if (failure is WriteFailure) throw failure.failure
                throw failure
            }
        if (!complete) {
            // Too large to convert: the copy so far, then the rest of the transfer.
            warn(SOURCE_TOO_LARGE, consumer, ImageOrigin.ONLINE, target, key, null)
            val read =
                try {
                    Files.newInputStream(copy)
                } catch (failure: IOException) {
                    files.discard(copy)
                    abort(content)
                    throw failure
                }
            return content.copy(input = deleting(SequenceInputStream(read, content.input), copy))
        }
        runCatching { content.close() }
        val outcome =
            try {
                slots.holding { write(copy, target, null) }
            } catch (interrupted: InterruptedException) {
                files.discard(copy)
                throw interrupted
            }
        if (outcome is Outcome.Converted) return outcome.content
        if (outcome is Outcome.Failed) warn(outcome.code, consumer, ImageOrigin.ONLINE, target, key, null)
        // Kept by the engine (animated) or failed: the copy holds the original.
        return try {
            ReaderImageContent(content.contentType, Files.size(copy), null, deleting(Files.newInputStream(copy), copy))
        } catch (failure: IOException) {
            files.discard(copy)
            throw failure
        }
    }

    /** Whether what the header of an online image tells already keeps it, before anything is copied. */
    private fun kept(
        inspection: ImageInspection,
        target: ImageConversionTarget,
    ): Boolean {
        val format = inspection.format
        if (ImageEncodingBusinessService.writeAs(format, false, 1, 1, target) == ImageEncoding.Keep) return true
        val width = inspection.width ?: return false
        val height = inspection.height ?: return false
        val animated = inspection.animated ?: return false
        return ImageEncodingBusinessService.writeAs(format, animated, width, height, target) == ImageEncoding.Keep
    }

    /**
     * Writes [copy] for [target] next to it. A converted image is served from the file written, with
     * [checksum] (null online), and its content deletes the files of [copy] when closed; a cancellation
     * deletes them at once. Otherwise the caller still owns [copy] and the files next to it.
     */
    private fun write(
        copy: Path,
        target: ImageConversionTarget,
        checksum: String?,
    ): Outcome =
        try {
            when (val result = writer.write(copy, copy.parent, "${stem(copy)}$OUTPUT_SUFFIX", target, ::interrupted)) {
                ImageWriteResult.Kept -> {
                    Outcome.Kept
                }

                is ImageWriteResult.Written -> {
                    val content =
                        ReaderImageContent(
                            ServedImageEncoding.contentType(result.format),
                            result.bytes,
                            checksum,
                            deleting(Files.newInputStream(result.file), copy),
                            ServedImageEncoding.token(encodingOf(result, target)),
                        )
                    Outcome.Converted(content)
                }
            }
        } catch (failure: FileFailure) {
            if (failure.code != CANCELLED) throw failure
            files.discard(copy)
            Thread.interrupted()
            throw InterruptedException()
        } catch (failure: ImageEngineFailure) {
            Outcome.Failed(failure.code)
        } catch (_: IOException) {
            Outcome.Failed(FILES_FAILED)
        } catch (failure: Throwable) {
            files.discard(copy)
            throw failure
        }

    /**
     * Writes [prefix] and then [input] to [file], at most [MAX_SOURCE_BYTES] (false when there was
     * more, with what was read in [file]); stops with [InterruptedException] when the thread is
     * interrupted. A failure to write is a [WriteFailure]; a failure to read is thrown as it is.
     */
    private fun copyInto(
        file: Path,
        prefix: ByteArray,
        input: InputStream,
    ): Boolean {
        val output: OutputStream =
            try {
                Files.newOutputStream(file, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            } catch (failure: IOException) {
                throw WriteFailure(failure)
            }
        val complete =
            try {
                pump(output, prefix, input)
            } catch (failure: Throwable) {
                runCatching { output.close() }
                throw failure
            }
        try {
            output.close()
        } catch (failure: IOException) {
            throw WriteFailure(failure)
        }
        return complete
    }

    private fun pump(
        output: OutputStream,
        prefix: ByteArray,
        input: InputStream,
    ): Boolean {
        put(output, prefix, prefix.size)
        var total = prefix.size.toLong()
        val buffer = ByteArray(COPY_BUFFER)
        while (total <= MAX_SOURCE_BYTES) {
            if (Thread.currentThread().isInterrupted) {
                Thread.interrupted()
                throw InterruptedException()
            }
            val read = input.read(buffer)
            if (read < 0) return true
            put(output, buffer, read)
            total += read
        }
        return false
    }

    private fun put(
        output: OutputStream,
        bytes: ByteArray,
        length: Int,
    ) {
        try {
            output.write(bytes, 0, length)
        } catch (failure: IOException) {
            throw WriteFailure(failure)
        }
    }

    /** [input], whose close deletes the files of [copy], after closing it (as Windows requires). */
    private fun deleting(
        input: InputStream,
        copy: Path,
    ): InputStream =
        object : FilterInputStream(input) {
            private val closed = AtomicBoolean()

            override fun close() {
                if (!closed.compareAndSet(false, true)) return
                try {
                    super.close()
                } finally {
                    files.discard(copy)
                }
            }
        }

    /** The encoding [written] holds: the target's, or JPEG at its quality for an image too large for WebP. */
    private fun encodingOf(
        written: ImageWriteResult.Written,
        target: ImageConversionTarget,
    ): ImageEncoding =
        if (written.format == target.encoding.format) target.encoding else ImageEncodingBusinessService.jpegFallback(target.encoding)

    /** The target that converts images of [origin] for [consumer], or null when they are served as stored. */
    private fun target(
        consumer: ImageConsumer,
        origin: ImageOrigin,
    ): ImageConversionTarget? {
        val rule = RealTimeConversionBusinessService.effective(snapshot().rules, consumer, origin) ?: return null
        return (rule.target as? RealTimeConversionTarget.Convert)?.target
    }

    /** The encoding of a downloaded image for [target], from its manifest entry and, when it matters, its header. */
    private fun decide(
        target: ImageConversionTarget,
        source: RealTimeImageSource.Downloaded,
    ): ImageEncoding {
        val image = source.image
        val format = ServedImageEncoding.format(image.contentType) ?: return ImageEncoding.Keep
        // Kept whatever the animation and size: settled without reading the image.
        if (ImageEncodingBusinessService.writeAs(format, false, 1, 1, target) == ImageEncoding.Keep) return ImageEncoding.Keep
        // Another format (an AVIF) is animated only once the engine found it so while converting it.
        val animated = if (format in ANIMATED_FORMATS) animated(source) else remembered(image.checksum) ?: false
        return ImageEncodingBusinessService.writeAs(format, animated, image.width, image.height, target)
    }

    /** Whether the downloaded image is animated, remembered by checksum; an unreadable header counts as still. */
    private fun animated(source: RealTimeImageSource.Downloaded): Boolean {
        val checksum = source.image.checksum
        remembered(checksum)?.let { return it }
        val animated =
            try {
                source.open()?.use { content -> inspector.inspect(content.input)?.animated ?: false } ?: return false
            } catch (_: IOException) {
                return false
            }
        remember(checksum, animated)
        return animated
    }

    private fun remembered(checksum: String): Boolean? = synchronized(animations) { animations[checksum] }

    private fun remember(
        checksum: String,
        animated: Boolean,
    ) {
        synchronized(animations) { animations[checksum] = animated }
    }

    private fun snapshot(): Snapshot {
        snapshot.get()?.let { return it }
        synchronized(loading) {
            snapshot.get()?.let { return it }
            val seen = generation.get()
            val settings = store.settings()
            val loaded = Snapshot(settings.rules.map { it.rule })
            // A save while loading wins: this snapshot serves only the current call.
            if (generation.get() == seen) {
                slots.resize(RealTimeConversionBusinessService.slotsInForce(settings.slots, processors()))
                snapshot.set(loaded)
            }
            return loaded
        }
    }

    /** One `WARN` per [key] in [WARNING_WINDOW_MILLIS]; never a path, an upstream text or an engine message. */
    private fun warn(
        code: String,
        consumer: ImageConsumer,
        origin: ImageOrigin,
        target: ImageConversionTarget,
        key: String,
        checksum: String?,
    ) {
        val now = clock()
        val fresh =
            synchronized(warnings) {
                val last = warnings[key]
                (last == null || now - last >= WARNING_WINDOW_MILLIS).also { if (it) warnings[key] = now }
            }
        if (!fresh) return
        val image = checksum?.let { ", image ${it.take(CHECKSUM_PREFIX)}" }.orEmpty()
        log.warn(
            "Real-time image conversion to ${target.encoding.format?.name} failed and served the original: " +
                "code $code, consumer ${consumer.name}, origin ${origin.name}$image",
        )
    }

    /** Ends an online transfer the conversion gives up on. */
    private fun abort(content: ReaderImageContent) {
        runCatching { content.cancel() }
        runCatching { content.close() }
    }

    private fun interrupted(): Boolean = Thread.currentThread().isInterrupted

    private fun stem(file: Path): String = file.fileName.toString().substringBefore('.')

    companion object {
        /**
         * The largest image converted: 64 MiB, far above any chapter page. A larger one is served as
         * it is, as a failure, so one request never holds more than this in the conversion folder.
         */
        const val MAX_SOURCE_BYTES: Long = 64L * 1024 * 1024

        /** How long a failed image logs no second warning. */
        const val WARNING_WINDOW_MILLIS: Long = 60L * 60 * 1000

        /** Failed images remembered for [WARNING_WINDOW_MILLIS]; beyond that the oldest may warn again. */
        const val WARNING_KEYS = 1024

        /** Downloaded images whose animation is remembered, by checksum. */
        const val ANIMATION_CACHE = 4096

        /** The code of a source above [MAX_SOURCE_BYTES]. */
        const val SOURCE_TOO_LARGE = "IMAGE_TOO_LARGE_TO_CONVERT"

        /** The code of a conversion file that could not be created, written or read. */
        const val FILES_FAILED = "CONVERSION_FILES_FAILED"

        private const val CANCELLED = "CANCELLED"
        private const val OUTPUT_SUFFIX = "-converted"
        private const val UNKNOWN_EXTENSION = "img"
        private const val FINGERPRINT_LENGTH = 16
        private const val CHECKSUM_PREFIX = 12
        private const val COPY_BUFFER = 64 * 1024

        /** The header bytes an online image is decided from before anything is copied. */
        private const val PEEK_BYTES = 256 * 1024

        /** Formats whose animation the header tells and can keep an image the rule would convert. */
        private val ANIMATED_FORMATS = setOf(ImageFormat.GIF, ImageFormat.WEBP, ImageFormat.PNG)
    }
}
