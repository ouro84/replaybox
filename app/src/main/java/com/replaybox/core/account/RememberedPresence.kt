package com.replaybox.core.account

/** [inner], remembering whether it holds an account: Providers.all asks on every access. */
internal class RememberedPresence(private val inner: StoredCredentials) : StoredCredentials by inner {
    private var known: Boolean? = null

    @Synchronized
    fun present(): Boolean = known ?: (inner.read() != null).also { known = it }

    @Synchronized
    override fun save(email: String, password: String) {
        inner.save(email, password)
        known = true
    }

    @Synchronized
    override fun clear() {
        inner.clear()
        known = false
    }
}
