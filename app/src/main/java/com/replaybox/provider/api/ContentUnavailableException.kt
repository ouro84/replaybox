package com.replaybox.provider.api

/**
 * The Provider answered, and the answer is that this Épisode cannot be watched now. Not a
 * breakdown: asking again gives the same answer, and the on-box Santé does not count it. The
 * player shows one French sentence per [reason].
 */
class ContentUnavailableException(val reason: Reason) : Exception(reason.name) {

    enum class Reason {
        /** Announced: only a trailer is online under its id. */
        NOT_YET_AVAILABLE,
        EXPIRED,
        GEOBLOCKED,

        /** 16+: online from 22:00 to 06:00 only. */
        AGE_SLOT,
    }
}
