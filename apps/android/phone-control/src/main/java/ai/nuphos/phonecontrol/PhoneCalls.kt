package ai.nuphos.phonecontrol

/** Retain only IDs across reconnects. An interrupted action must never be replayed. */
internal class PhoneCalls {
    private val recent = linkedSetOf<String>()

    fun accept(id: String): Boolean {
        if (id.isBlank() || !recent.add(id)) return false
        if (recent.size > 256) recent.remove(recent.first())
        return true
    }
}
