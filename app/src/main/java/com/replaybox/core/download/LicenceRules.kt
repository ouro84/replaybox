package com.replaybox.core.download

/** The licences a Provider lends for a time (TF1+, 24 h). M6+ gives no end, France TV and Arte no licence. */
object LicenceRules {
    /** Opening « Téléchargements » with a network asks again below this: enough for an evening without one. */
    const val EARLY_MS = 12 * 3_600_000L

    /** The file is here and does not play until a new licence is asked: « Connexion requise ». */
    fun ended(record: DownloadRecord, now: Long): Boolean = record.source?.licenceEndsAt?.let { it <= now } ?: false

    /** Worth asking again; not once the Provider refused. */
    fun due(record: DownloadRecord, now: Long): Boolean {
        val end = record.source?.licenceEndsAt ?: return false
        return record.completedAt != null && record.failure != DownloadFailure.REFUSED && end - now < EARLY_MS
    }
}
