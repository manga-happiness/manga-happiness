package app.mangahappiness.domain.models.download

import app.mangahappiness.domain.models.source.SourceReference

data class DownloadPage(
    val jobId: String,
    val id: String,
    val index: Int,
    val reference: SourceReference,
    val status: PageStatus = PageStatus.PENDING,
    val attempts: Int = 0,
    val operationId: String? = null,
    val leaseOwner: String? = null,
    val leaseExpiresAt: Long? = null,
    val fileName: String? = null,
    val contentType: String? = null,
    val bytes: Long? = null,
    val checksum: String? = null,
    val errorCode: String? = null,
    val nextAttemptAt: Long = 0,
)
