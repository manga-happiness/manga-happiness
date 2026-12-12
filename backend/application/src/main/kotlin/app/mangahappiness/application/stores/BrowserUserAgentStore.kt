package app.mangahappiness.application.stores

import app.mangahappiness.application.models.BrowserUserAgent

/** The shared User-Agent as last observed, so a restart keeps the identity (and cookies) of the sessions. */
interface BrowserUserAgentStore {
    fun browserUserAgent(): BrowserUserAgent?

    fun saveBrowserUserAgent(value: BrowserUserAgent)
}
