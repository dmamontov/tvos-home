package com.dmamontov.tvoshome

/** The quick path fails closed without the native rule set. */
internal object OptimizerPolicy {
    const val ADS = 1
    const val TELEMETRY = 2
    const val APPS = 3
    const val PROTECTED = 4
    const val PLAY_STORE = 5
    const val SEARCH_ASSISTANT = 6
    const val ASSISTANT = 7
    const val ASSISTANT_HELPER = 8

    fun google(kind:Int) = kind in PLAY_STORE..ASSISTANT_HELPER
    fun googleChoices(inventory:Map<String,Boolean>):List<String> {
        if (!NativeCore.READY) return emptyList()
        return inventory.keys.filter { google(group(it)) }.sortedWith(compareBy({ group(it) }, { it }))
    }

    // A profile match is never a substitute for selecting an individual Google package.
    fun eligible(pkg:String, approvedProfile:Collection<String>, selected:Set<String>, live:Map<String,Boolean>):Boolean {
        if (!NativeCore.READY || pkg !in selected || live[pkg]!=true) return false
        val kind=group(pkg)
        return google(kind) || (kind in ADS..APPS && pkg in approvedProfile)
    }

    @JvmStatic external fun confidence(model: Boolean, brand: Boolean, board: Boolean, product: Boolean,
        firmware: Boolean, os: Boolean, ambiguous: Boolean, present: Int, total: Int, reviewed: Boolean): Int
    @JvmStatic external fun capability(supported:Boolean, authorized:Boolean, partial:Boolean, blocked:Boolean):Int
    @JvmStatic external fun group(pkg: String): Int
    @JvmStatic external fun decide(phase: Int, readable: Boolean, before: Boolean, after: Boolean,
        owned: Boolean, allowed: Boolean): Int
}

/** Durable transitions. A command returning without an error isn't evidence of a change. */
internal class ChangeSet(val device: String, val user: Int, val created: Long, val entries: List<Change>,
    val profile:String="", val revision:String="", val version:String="", val home:String="", val debug:Boolean?=null) {
    data class Change(val key: String, val before: String, val after: String, var state: State = State.PLANNED)
    enum class State { PLANNED, WRITING, APPLIED, FAILED, CONFLICT, UNKNOWN, UNDOING, UNDONE, SKIPPED, RESTORE_FAILED }
    interface Device {
        fun matches(device: String, user: Int): Boolean
        fun read(key: String): String?
        fun allowed(entry: Change, undo: Boolean): Boolean
        fun write(key: String, value: String)
    }

    fun run(target: Device, undo: Boolean, selected: Set<String>, persist: () -> Unit) {
        check(NativeCore.READY && entries.map { it.key }.distinct().size == entries.size)
        val order = if (undo) entries.asReversed() else entries
        for (item in order) {
            if (item.key !in selected) continue
            if (!target.matches(device, user)) error("DEVICE_CHANGED")
            fun read() = try { target.read(item.key) } catch (_: Exception) { null }
            val current = read()
            if (current == null) error("UNREADABLE")
            // Reconcile an interrupted dispatch before deciding whether to retry.
            if (item.state in setOf(State.WRITING, State.UNKNOWN, State.UNDOING)) {
                val restoring = item.state == State.UNDOING
                item.state = when (current) {
                    item.after -> if (restoring) State.RESTORE_FAILED else State.APPLIED
                    item.before -> if (restoring) State.UNDONE else State.FAILED
                    else -> State.CONFLICT
                }
                persist()
                if (!undo) continue
            }
            val owns = item.state == State.APPLIED || item.state == State.RESTORE_FAILED
            if (undo && !owns || !undo && item.state !in setOf(State.PLANNED,State.FAILED)) continue
            val decision = OptimizerPolicy.decide(if (undo) 2 else 0, true, current == item.before,
                current == item.after, owns, target.allowed(item,undo))
            if (decision != 1) {
                item.state = when {
                    decision == 4 -> State.CONFLICT
                    undo && current == item.before -> State.UNDONE
                    undo -> State.RESTORE_FAILED
                    else -> State.SKIPPED
                }
                persist()
                continue
            }
            item.state = if (undo) State.UNDOING else State.WRITING
            persist()
            val requested = if (undo) item.before else item.after
            val error = try { target.write(item.key, requested); null } catch (ex: Exception) { ex }
            val actual = read()
            item.state = when (OptimizerPolicy.decide(1,actual != null,actual == current,
                actual == requested,owns,true)) {
                2 -> if (undo) State.UNDONE else State.APPLIED
                3 -> if (undo) State.RESTORE_FAILED else State.FAILED
                4 -> State.CONFLICT
                else -> if (undo) State.UNDOING else State.UNKNOWN
            }
            persist()
            if (actual == null || error != null) throw error ?: IllegalStateException("UNREADABLE")
        }
    }
}
