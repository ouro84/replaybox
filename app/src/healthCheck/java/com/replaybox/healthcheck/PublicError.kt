package com.replaybox.healthcheck

/**
 * Error text fit for the public log, issue and status file: one line, without anything signed. An
 * exception may quote the URL it failed on, or a piece of the answer it could not read. URLs are cut
 * to their host, queries dropped, and what looks like a token or is named like one is removed.
 */
internal fun publicError(message: String?): String =
    message.orEmpty().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        .replace(URL_OR_LONG_RUN) { match ->
            val host = match.groupValues[2]
            when {
                host.isNotEmpty() -> "${match.groupValues[1]}$host/…"
                HOST.matches(match.value) -> match.value
                else -> "…"
            }
        }
        .replace(QUERY, "?…")
        .replace(NAMED_SECRET, "$1…")
        .take(200)

/** The scheme and host of a URL (without `user:password@`), or 32 characters and more in one piece. */
private val URL_OR_LONG_RUN =
    Regex("""(https?://)(?:[^/\s"'@]*@)?([^/?#\s"']+)[^\s"']*|[\w~=*%+./-]{32,}""", RegexOption.IGNORE_CASE)

/** OkHttp's `host/address`, worth keeping. */
private val HOST = Regex("""[a-z0-9-]+(\.[a-z0-9-]+)*\.[a-z]{2,6}(/[\d.]*)?""")

private val QUERY = Regex("""\?[^\s"']{2,}""")

private val NAMED_SECRET = Regex(
    """\b((?:token|hmac|exp|acl|hdnea|hdnts|sig|signature|password|uid)["']?\s*[=:]\s*["']?|bearer\s+)[^\s"',;)&]+""",
    RegexOption.IGNORE_CASE,
)
