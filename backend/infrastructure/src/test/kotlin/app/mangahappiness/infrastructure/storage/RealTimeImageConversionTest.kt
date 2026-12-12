package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.models.RealTimeConversionRuleEdit
import app.mangahappiness.application.models.RealTimeConversionRuleEntry
import app.mangahappiness.application.models.RealTimeConversionSettings
import app.mangahappiness.application.models.RealTimeImageSource
import app.mangahappiness.application.models.ServedImageEncoding
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.services.RealTimeImageConversion
import app.mangahappiness.application.stores.RealTimeConversionStore
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageOrigin
import app.mangahappiness.domain.models.image.ImageOriginScope
import app.mangahappiness.domain.models.image.RealTimeConversionRule
import app.mangahappiness.domain.models.image.RealTimeConversionTarget
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The real-time conversion over an engine double ([FakeImageEngine]), the header inspector and the
 * real conversion folder: what is converted, what is served as stored, the slots, failures and
 * cancellation, and that no file outlives its response.
 */
class RealTimeImageConversionTest {
    @TempDir lateinit var directory: Path

    private val folder: Path by lazy { directory.resolve("conversions") }

    /** The saved rules, read by the conversion; [reads] counts the store reads. */
    private class Rules(
        @Volatile var settings: RealTimeConversionSettings,
    ) : RealTimeConversionStore {
        val reads = AtomicInteger()

        override fun settings(): RealTimeConversionSettings = settings.also { reads.incrementAndGet() }

        override fun replace(
            expectedRevision: Long,
            rules: List<RealTimeConversionRuleEdit>,
            slots: Int,
            convertOpdsArchives: Boolean?,
        ): RealTimeConversionSettings = error("The conversion never saves rules")
    }

    private inner class Fixture(
        rules: List<RealTimeConversionRule>,
        val engine: ImageEngine = FakeImageEngine(),
        slots: Int = 2,
        processors: Int = 4,
    ) {
        val store = Rules(settings(rules, slots))
        val log = RecordingWorkLog()
        val now = AtomicLong(1_000)
        val files = LocalRealTimeConversionFiles(folder).also { it.prepare() }
        val service =
            RealTimeImageConversion(
                store,
                testWriter(engine),
                HeaderImageInspector(),
                files,
                log,
                processors = { processors },
                clock = now::get,
            )

        fun save(
            rules: List<RealTimeConversionRule>,
            slots: Int = 2,
        ) {
            store.settings = settings(rules, slots, store.settings.revision + 1)
            service.invalidate()
        }
    }

    private fun settings(
        rules: List<RealTimeConversionRule>,
        slots: Int,
        revision: Long = 1,
    ) = RealTimeConversionSettings(revision, slots, rules.mapIndexed { index, rule -> RealTimeConversionRuleEntry("rule-$index", 1, rule) })

    private fun converting(
        encoding: ImageEncoding,
        sources: Set<ImageFormat> = ImageConversionTarget.ALL_SOURCE_FORMATS,
        consumers: Set<ImageConsumer> = ImageConsumer.entries.toSet(),
        origin: ImageOriginScope = ImageOriginScope.ALL,
    ) = RealTimeConversionRule(true, consumers, origin, RealTimeConversionTarget.Convert(ImageConversionTarget(encoding, sources)))

    private fun keeping(consumers: Set<ImageConsumer>) =
        RealTimeConversionRule(true, consumers, ImageOriginScope.ALL, RealTimeConversionTarget.DoNotConvert)

    /** A stored image of a downloaded chapter; [opens] counts how often its bytes were opened. */
    private class Stored(
        val bytes: ByteArray,
        type: String,
        width: Int,
        height: Int,
        declaredLength: Long = bytes.size.toLong(),
    ) {
        val checksum: String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        val opens = AtomicInteger()
        val source =
            RealTimeImageSource.Downloaded(OutputImage(0, 1, width, height, type, checksum)) {
                opens.incrementAndGet()
                ReaderImageContent(type, declaredLength, checksum, bytes.inputStream())
            }
    }

    /** An online image as the runner streams it, recording its close and its cancellation. */
    private class Online(
        val bytes: ByteArray,
        type: String,
    ) {
        val closed = AtomicBoolean()
        val cancelled = AtomicBoolean()
        private val input: InputStream =
            object : FilterInputStream(bytes.inputStream()) {
                override fun close() {
                    closed.set(true)
                    super.close()
                }
            }
        val source =
            RealTimeImageSource.Online(
                ReaderImageContent(type, bytes.size.toLong(), null, input) { cancelled.set(true) },
                "reading:3",
            )
    }

    private fun resource(name: String): ByteArray = javaClass.getResourceAsStream("/images/$name")!!.use { it.readBytes() }

    private fun leftovers(): List<String> = Files.list(folder).use { files -> files.map { it.fileName.toString() }.sorted().toList() }

    private fun ReaderImageContent.bytes(): ByteArray = use { it.input.readAllBytes() }

    private fun assertServedAsStored(
        stored: Stored,
        content: ReaderImageContent?,
        type: String,
    ) {
        checkNotNull(content)
        assertEquals(type, content.contentType)
        assertEquals("", content.encodingToken)
        assertEquals(stored.checksum, content.checksum)
        assertArrayEquals(stored.bytes, content.bytes())
    }

    @Test
    fun `an image without a converting rule, or already in the target format, is served as stored without the engine or a file`() {
        val webp = Stored(TestImages.webpHeader(10, 14), "image/webp", 10, 14)
        val jpeg = Stored(TestImages.jpegHeader(10, 14), "image/jpeg", 10, 14)
        // No rule at all.
        val empty = Fixture(emptyList())
        assertEquals(ServedImageEncoding("image/webp", ""), empty.service.announce(ImageConsumer.WEB_READER, webp.source))
        assertServedAsStored(webp, empty.service.serve(ImageConsumer.WEB_READER, webp.source), "image/webp")
        // A JPEG page for a JPEG rule, and a "Não converter" exception above the rule.
        val rules = Fixture(listOf(keeping(setOf(ImageConsumer.READING_API)), converting(ImageEncoding.Jpeg(80))))
        assertEquals(ServedImageEncoding("image/jpeg", ""), rules.service.announce(ImageConsumer.WEB_READER, jpeg.source))
        assertServedAsStored(jpeg, rules.service.serve(ImageConsumer.WEB_READER, jpeg.source), "image/jpeg")
        assertEquals(ServedImageEncoding("image/webp", ""), rules.service.announce(ImageConsumer.READING_API, webp.source))
        assertServedAsStored(webp, rules.service.serve(ImageConsumer.READING_API, webp.source), "image/webp")
        // Each serve opened its image once; nothing else read it, and the engine was never asked.
        assertEquals(2, webp.opens.get())
        assertEquals(1, jpeg.opens.get())
        for (fixture in listOf(empty, rules)) {
            val engine = fixture.engine as FakeImageEngine
            assertTrue(engine.renders.isEmpty() && engine.probes.isEmpty())
        }
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `a format outside the filter is served as stored`() {
        val png = Stored(TestImages.png(10, 14), "image/png", 10, 14)
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP, ImageFormat.AVIF))))
        assertEquals(ServedImageEncoding("image/png", ""), fixture.service.announce(ImageConsumer.WEB_READER, png.source))
        assertServedAsStored(png, fixture.service.serve(ImageConsumer.WEB_READER, png.source), "image/png")
        assertTrue((fixture.engine as FakeImageEngine).renders.isEmpty())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `a WebP page for a JPEG rule is served as JPEG with its length, type and token, and its files go when it is closed`() {
        val webp = Stored(TestImages.webpHeader(10, 14), "image/webp", 10, 14)
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(90), setOf(ImageFormat.WEBP))))
        assertEquals(ServedImageEncoding("image/jpeg", "jpeg90"), fixture.service.announce(ImageConsumer.READING_API, webp.source))
        val content = checkNotNull(fixture.service.serve(ImageConsumer.READING_API, webp.source))
        assertEquals("image/jpeg", content.contentType)
        assertEquals("jpeg90", content.encodingToken)
        assertEquals(webp.checksum, content.checksum)
        // The slot is back once converted, before the client reads anything.
        assertEquals(0, fixture.service.running)
        assertEquals(2, leftovers().size, "the copy and the converted image, until the response ends")
        val bytes = content.bytes()
        assertEquals(content.contentLength, bytes.size.toLong())
        assertEquals("jpg", ImageHeaders.detect(bytes))
        assertEquals(10 to 14, ImageHeaders.dimensions(bytes))
        assertEquals(listOf<ImageEncoding>(ImageEncoding.Jpeg(90)), (fixture.engine as FakeImageEngine).encodings)
        assertEquals(emptyList<String>(), leftovers())
        assertTrue(fixture.log.lines.isEmpty(), "a conversion that succeeds logs nothing")
    }

    @Test
    fun `a page too tall for a WebP rule is announced and served as JPEG at the rule's quality`() {
        val tall = Stored(TestImages.pngHeader(800, 20_000), "image/png", 800, 20_000)
        val fixture = Fixture(listOf(converting(ImageEncoding.Webp(80))))
        val announced = fixture.service.announce(ImageConsumer.WEB_READER, tall.source)
        assertEquals(ServedImageEncoding("image/jpeg", "jpeg80"), announced)
        val content = checkNotNull(fixture.service.serve(ImageConsumer.WEB_READER, tall.source))
        assertEquals(announced.contentType, content.contentType)
        assertEquals(announced.token, content.encodingToken)
        assertEquals("jpg", ImageHeaders.detect(content.bytes()))
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `an animated page is served as stored, and its header is read once`() {
        val animated = Stored(resource("animated.webp"), "image/webp", 10, 60)
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(90))))
        assertEquals(ServedImageEncoding("image/webp", ""), fixture.service.announce(ImageConsumer.WEB_READER, animated.source))
        assertEquals(ServedImageEncoding("image/webp", ""), fixture.service.announce(ImageConsumer.READING_API, animated.source))
        assertEquals(1, animated.opens.get(), "the animation is remembered by checksum")
        assertServedAsStored(animated, fixture.service.serve(ImageConsumer.WEB_READER, animated.source), "image/webp")
        assertEquals(2, animated.opens.get())
        assertTrue((fixture.engine as FakeImageEngine).renders.isEmpty())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `an engine failure serves the stored image with one WARN for repeated requests and no path`() {
        val webp = Stored(TestImages.webpHeader(10, 14), "image/webp", 10, 14)
        val engine = FakeImageEngine { _, _ -> throw ImageEngineFailure(ImageEngineFailure.FAILED) }
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(90))), engine)
        repeat(3) {
            assertServedAsStored(webp, fixture.service.serve(ImageConsumer.WEB_READER, webp.source), "image/webp")
            assertEquals(emptyList<String>(), leftovers())
        }
        assertEquals(3, engine.renders.size)
        val line = fixture.log.lines.single()
        assertTrue(line.startsWith("WARN "), line)
        for (part in listOf("IMAGE_ENGINE_FAILED", "WEB_READER", "DOWNLOADED", "JPEG")) assertTrue(part in line, "$part in $line")
        assertFalse(directory.toString() in line || Regex("""[A-Za-z]:\\|/[^ ]+/""").containsMatchIn(line), "no path in $line")
        // Past the window, the same image warns again.
        fixture.now.addAndGet(RealTimeImageConversion.WARNING_WINDOW_MILLIS)
        fixture.service.serve(ImageConsumer.WEB_READER, webp.source)?.close()
        assertEquals(2, fixture.log.lines.size)
    }

    @Test
    fun `an image above the size limit is served as stored with a warning, without a file`() {
        val webp =
            Stored(TestImages.webpHeader(10, 14), "image/webp", 10, 14, declaredLength = RealTimeImageConversion.MAX_SOURCE_BYTES + 1)
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(90))))
        val content = checkNotNull(fixture.service.serve(ImageConsumer.READING_API, webp.source))
        assertEquals("image/webp", content.contentType)
        assertEquals("", content.encodingToken)
        assertArrayEquals(webp.bytes, content.bytes())
        assertTrue(RealTimeImageConversion.SOURCE_TOO_LARGE in fixture.log.lines.single())
        assertTrue((fixture.engine as FakeImageEngine).renders.isEmpty())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `a request that leaves while it waits for a slot starts no conversion and leaves no file`() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val engine =
            FakeImageEngine { call, _ ->
                if (call == 1) {
                    started.countDown()
                    finish.await()
                }
            }
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(90))), engine, slots = 1)
        val first = Stored(TestImages.webpHeader(10, 14), "image/webp", 10, 14)
        val second = Stored(TestImages.webpHeader(12, 16), "image/webp", 12, 16)
        val converted = AtomicReference<ReaderImageContent?>()
        val running = Thread { converted.set(fixture.service.serve(ImageConsumer.WEB_READER, first.source)) }.also { it.start() }
        assertTrue(started.await(10, TimeUnit.SECONDS))
        val waited = AtomicReference<Throwable?>()
        val waiting =
            Thread {
                try {
                    fixture.service.serve(ImageConsumer.WEB_READER, second.source)
                } catch (failure: Throwable) {
                    waited.set(failure)
                }
            }.also { it.start() }
        until { fixture.service.waiting == 1 }
        val before = leftovers()
        waiting.interrupt()
        waiting.join(TimeUnit.SECONDS.toMillis(10))
        assertTrue(waited.get() is InterruptedException, "got ${waited.get()}")
        assertEquals(0, fixture.service.waiting)
        assertEquals(before, leftovers(), "the request that left copied nothing")
        assertEquals(1, second.opens.get(), "only its announcement read its header")
        finish.countDown()
        running.join(TimeUnit.SECONDS.toMillis(10))
        assertEquals(1, engine.renders.size)
        assertEquals("jpeg90", checkNotNull(converted.get()).encodingToken)
        converted.get()?.close()
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `a request that leaves during the conversion stops the engine and leaves no file`() {
        val engine = FakeImageEngine { _, _ -> Thread.currentThread().interrupt() }
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(90))), engine)
        val webp = Stored(TestImages.webpHeader(10, 14), "image/webp", 10, 14)
        try {
            assertThrows<InterruptedException> { fixture.service.serve(ImageConsumer.WEB_READER, webp.source) }
        } finally {
            Thread.interrupted()
        }
        assertEquals(1, engine.renders.size)
        assertEquals(0, fixture.service.running)
        assertEquals(emptyList<String>(), leftovers())
        assertTrue(fixture.log.lines.isEmpty(), "a cancellation is no failure")
    }

    @Test
    fun `an online AVIF converted to JPEG leaves nothing on disk once closed`() {
        val avif = Online(resource("tall.avif"), "image/avif")
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(85), origin = ImageOriginScope.ONLINE_ONLY)))
        val content = checkNotNull(fixture.service.serve(ImageConsumer.WEB_READER, avif.source))
        assertTrue(avif.closed.get(), "the transfer was read to its end and closed")
        assertFalse(avif.cancelled.get())
        assertEquals("image/jpeg", content.contentType)
        assertEquals("jpeg85", content.encodingToken)
        assertNull(content.checksum)
        val bytes = content.bytes()
        assertEquals(content.contentLength, bytes.size.toLong())
        assertEquals(10 to 60, ImageHeaders.dimensions(bytes))
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun `an online image the rule keeps is streamed as it came, without a file`() {
        val jpeg = Online(TestImages.jpegHeader(10, 14), "image/jpeg")
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(85))))
        val content = checkNotNull(fixture.service.serve(ImageConsumer.WEB_READER, jpeg.source))
        assertEquals(emptyList<String>(), leftovers())
        assertEquals("image/jpeg", content.contentType)
        assertEquals("", content.encodingToken)
        assertArrayEquals(jpeg.bytes, content.bytes())
        assertTrue(jpeg.closed.get())
        assertTrue((fixture.engine as FakeImageEngine).renders.isEmpty())
    }

    @Test
    fun `an online conversion that fails serves the copy of the original, deleted when it is closed`() {
        val webp = Online(TestImages.webpHeader(10, 14), "image/webp")
        val engine = FakeImageEngine { _, _ -> throw ImageEngineFailure(ImageEngineFailure.TIMEOUT) }
        val fixture = Fixture(listOf(converting(ImageEncoding.Png)), engine)
        val content = checkNotNull(fixture.service.serve(ImageConsumer.WEB_READER, webp.source))
        assertEquals("image/webp", content.contentType)
        assertEquals("", content.encodingToken)
        assertEquals(1, leftovers().size, "only the copy of the original")
        assertArrayEquals(webp.bytes, content.bytes())
        assertEquals(emptyList<String>(), leftovers())
        val line = fixture.log.lines.single()
        assertTrue("IMAGE_ENGINE_TIMEOUT" in line && "ONLINE" in line && "WEB_READER" in line, line)
    }

    @Test
    fun `the fingerprint follows the effective target only, and the limit applies without a restart`() {
        val fixture = Fixture(listOf(converting(ImageEncoding.Jpeg(90), consumers = setOf(ImageConsumer.READING_API))), slots = 2)
        val api = fixture.service.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED)
        assertTrue(api.matches(Regex("[0-9a-f]{16}")), api)
        assertEquals("", fixture.service.fingerprint(ImageConsumer.WEB_READER, ImageOrigin.DOWNLOADED))
        assertEquals(2, fixture.service.slotLimit)
        // The snapshot is read once until it is invalidated.
        fixture.service.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED)
        assertEquals(1, fixture.store.reads.get())
        // A new limit applies at once and changes no fingerprint; one above the processors is held to them.
        fixture.save(
            fixture.store.settings.rules
                .map { it.rule },
            slots = 3,
        )
        assertEquals(3, fixture.service.slotLimit)
        assertEquals(api, fixture.service.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED))
        fixture.save(
            fixture.store.settings.rules
                .map { it.rule },
            slots = 8,
        )
        assertEquals(4, fixture.service.slotLimit)
        // Another quality changes it; a rule for another consumer, or a disabled one, does not.
        fixture.save(listOf(converting(ImageEncoding.Jpeg(80), consumers = setOf(ImageConsumer.READING_API))))
        val changed = fixture.service.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED)
        assertNotEquals(api, changed)
        fixture.save(
            listOf(
                converting(ImageEncoding.Webp(80), consumers = setOf(ImageConsumer.WEB_READER)),
                converting(ImageEncoding.Png).copy(enabled = false),
                converting(ImageEncoding.Jpeg(80), consumers = setOf(ImageConsumer.READING_API)),
            ),
        )
        assertEquals(changed, fixture.service.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED))
        // "Não converter" serves as stored, like no rule.
        fixture.save(listOf(keeping(setOf(ImageConsumer.READING_API)), converting(ImageEncoding.Jpeg(80))))
        assertEquals("", fixture.service.fingerprint(ImageConsumer.READING_API, ImageOrigin.DOWNLOADED))
    }

    @Test
    fun `a saved rule applies to the next image once the snapshot is invalidated`() {
        val webp = Stored(TestImages.webpHeader(10, 14), "image/webp", 10, 14)
        val fixture = Fixture(emptyList())
        assertEquals("", fixture.service.announce(ImageConsumer.WEB_READER, webp.source).token)
        fixture.store.settings = settings(listOf(converting(ImageEncoding.Jpeg(90))), 2, 2)
        // Still the snapshot in memory until the save invalidates it.
        assertEquals("", fixture.service.announce(ImageConsumer.WEB_READER, webp.source).token)
        fixture.service.invalidate()
        assertEquals("jpeg90", fixture.service.announce(ImageConsumer.WEB_READER, webp.source).token)
    }

    @Test
    fun `the folder is cleared at startup`() {
        val leftover = TestImages.write(folder.resolve("0123456789abcdef0123456789abcdef-converted.jpg"), TestImages.jpegHeader(1, 1))
        val copy = TestImages.write(folder.resolve("0123456789abcdef0123456789abcdef.webp"), TestImages.webpHeader(1, 1))
        val foreign = TestImages.write(folder.resolve("notes.txt"), "kept".toByteArray())
        assertEquals(2, LocalRealTimeConversionFiles(folder).prepare())
        assertFalse(Files.exists(leftover) || Files.exists(copy))
        assertTrue(Files.exists(foreign))
    }

    private fun until(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out" }
            Thread.onSpinWait()
        }
    }
}
