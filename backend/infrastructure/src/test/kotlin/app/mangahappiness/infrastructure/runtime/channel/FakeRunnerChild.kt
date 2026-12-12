package app.mangahappiness.infrastructure.runtime.channel

import java.io.BufferedOutputStream
import java.io.DataOutputStream

/**
 * Tiny child process for channel tests: writes [args][0] heartbeat frames to stdout, each
 * preceded by a stderr line of [args][1] bytes, then exits. Uses only the Kotlin standard library.
 */
object FakeRunnerChild {
    @JvmStatic
    fun main(args: Array<String>) {
        val frames = args[0].toInt()
        val stderrLine = ByteArray(args[1].toInt()) { 'x'.code.toByte() } + '\n'.code.toByte()
        val out = DataOutputStream(BufferedOutputStream(System.out))
        repeat(frames) { index ->
            System.err.write(stderrLine)
            System.err.flush()
            val header = """{"t":"heartbeat","at":$index}""".encodeToByteArray()
            out.writeInt(header.size + 1)
            out.write(header)
            out.write('\n'.code)
            out.flush()
        }
    }
}
