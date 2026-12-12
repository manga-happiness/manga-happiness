package app.mangahappiness.server

import app.mangahappiness.server.composition.MangaServer
import app.mangahappiness.server.composition.ServerSettings
import java.util.concurrent.CountDownLatch

/** Starts the backend; `--key=value` arguments override configuration values. */
fun main(args: Array<String>) {
    System.setProperty("jdk.http.auth.tunneling.disabledSchemes", "")
    val server = MangaServer.start(ServerSettings.fromArguments(args))
    val stopped = CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            server.close()
            stopped.countDown()
        },
    )
    stopped.await()
}
