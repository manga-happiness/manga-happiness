package app.mangahappiness.application.models

import app.mangahappiness.domain.models.mihon.MihonCredential
import app.mangahappiness.domain.models.mihon.MihonImportSession
import app.mangahappiness.domain.models.mihon.MihonImportWork

/** A session as its owner sees it: the works in review and, for personal sessions, the credentials found. */
data class MihonImportView(
    val session: MihonImportSession,
    val works: List<MihonImportWork>,
    val credentials: List<MihonCredential>,
)
