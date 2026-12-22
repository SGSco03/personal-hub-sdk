package dev.personalhub.sdk

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

// RecordSync: the records sync engine (spec/APPS.md §5, docs/ARCHITECTURE.md §4). The app keeps its
// data and one bookkeeping row per record in its own storage (a RecordStore); the engine pushes what
// changed here, pulls what changed elsewhere and settles conflicts with a MergePolicy.
// Same algorithm, step by step, as the TypeScript client: conformance/cases/sync-*.json check both.

/** Bookkeeping of one record, next to the app's data. */
@Serializable
data class SyncRow(
    val collection: String,
    val id: String,
    /** The Hub's revision this device last saw (0: never sent). */
    val rev: Long = 0,
    /** Changed here and not sent yet. */
    val dirty: Boolean = false,
    /** Deleted here (and not sent yet). */
    val gone: Boolean = false,
    /** When it last changed here (ms). Tells "changed again while sending" apart, and feeds newest-wins. */
    val changedAt: Long = 0,
)

/** A record's address. */
data class RecordKey(val collection: String, val id: String)

/** A local record, for the first sync. */
data class LocalRecord(val id: String, val data: JsonObject)

/** Where the app keeps its records (Room, SQLite, files…). */
interface RecordStore {
    /** The collections this app syncs; anything else on the Hub is ignored. */
    val collections: List<String>

    /** The local data of a record, or null if it doesn't exist here. */
    suspend fun get(collection: String, id: String): JsonObject?

    /** Every local record of a collection (for the first sync). */
    suspend fun all(collection: String): List<LocalRecord>

    /** Writes what the Hub has (null: delete it here). Must not mark anything dirty. */
    suspend fun writeRemote(collection: String, id: String, data: JsonObject?)

    /** Writes the result of a merge here (to be sent): same as [writeRemote] but for data the engine will push. */
    suspend fun writeMerged(collection: String, id: String, data: JsonObject)

    suspend fun row(collection: String, id: String): SyncRow?
    suspend fun rows(): List<SyncRow>
    suspend fun dirtyRows(): List<SyncRow>
    suspend fun setRow(row: SyncRow)
    suspend fun dropRow(collection: String, id: String)
}

/** Marks a record as changed here (call it whenever the app saves one). */
suspend fun RecordStore.markChanged(collection: String, id: String, now: Long = System.currentTimeMillis()) =
    setRow(SyncRow(collection, id, row(collection, id)?.rev ?: 0, dirty = true, gone = false, changedAt = now))

/** Marks a record as deleted here (call it when the app deletes one; keep the row until it's sent). */
suspend fun RecordStore.markDeleted(collection: String, id: String, now: Long = System.currentTimeMillis()) =
    setRow(SyncRow(collection, id, row(collection, id)?.rev ?: 0, dirty = true, gone = true, changedAt = now))

/** What to keep when a record changed here and on the Hub. */
sealed class Resolution {
    data object Remote : Resolution()
    data class Local(val data: JsonObject) : Resolution()
    data object Delete : Resolution()
}

/** One side of a conflict. [data] null: deleted on that side. [at]: when it changed (ms). */
data class Side(val data: JsonObject?, val at: Long)

/** Settles one record changed in two places. */
fun interface MergePolicy {
    fun resolve(collection: String, local: Side, remote: Side): Resolution

    companion object {
        /**
         * Newest wins: by the record's [field] (a number of ms, `updatedAt` by default) when it has one,
         * otherwise by when it changed here / on the Hub. On a tie the Hub wins.
         */
        fun newestWins(field: String = "updatedAt") = MergePolicy { _, local, remote ->
            fun stamp(s: Side): Double {
                val p = s.data?.get(field) as? JsonPrimitive
                return if (p != null && !p.isString && p.booleanOrNull == null) p.doubleOrNull ?: s.at.toDouble() else s.at.toDouble()
            }
            val l = stamp(local)
            val r = stamp(remote)
            when {
                local.data == null -> if (remote.data == null || l > r) Resolution.Delete else Resolution.Remote
                l > r -> Resolution.Local(local.data)
                else -> Resolution.Remote
            }
        }
    }
}

/** State the app stores between syncs (per Hub). */
@Serializable
data class SyncState(
    /** The Hub this belongs to (its base URL): another Hub starts with a first sync again. */
    val hub: String,
    val cursor: Long,
    val lastSyncAt: Long,
)

@Serializable
data class SyncResult(
    val pushed: Int,
    val pulled: Int,
    /** This round was a first sync with this Hub. */
    val first: Boolean,
)

data class SyncOutcome(val state: SyncState, val result: SyncResult)

/**
 * Before the first sync settles records by id: a chance to map local records onto the Hub's when ids
 * differ between devices (the same book added on two devices before syncing). It may rewrite or drop
 * local records; what's left is settled by id.
 */
typealias FirstSyncHook = suspend (remote: Map<RecordKey, AppRecord>, store: RecordStore) -> Unit

class RecordSync(
    private val records: Records,
    private val store: RecordStore,
    private val merge: MergePolicy = MergePolicy.newestWins(),
    private val firstSyncHook: FirstSyncHook? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Changes per request (the Hub accepts up to 500). */
    batch: Int = 500,
    /** Records per page when pulling. */
    private val pageSize: Int = 1000,
) {
    private val batch = batch.coerceIn(1, 500)

    private fun syncs(c: String) = c in store.collections

    /**
     * One round: a first sync if this device never synced with [hub] (or [state] is for another Hub),
     * then push and pull. Returns the state to store. Throws HubError (the state is unchanged then).
     */
    suspend fun sync(hub: String, state: SyncState?): SyncOutcome {
        val first = state == null || state.hub != hub || state.lastSyncAt == 0L
        var cursor: Long = if (first) 0L else state!!.cursor
        var pulled = 0
        if (first) {
            val r = firstSync()
            cursor = r.first
            pulled = r.second
        }
        val pushed = push()
        if (!first) {
            val r = pull(cursor)
            cursor = r.first
            pulled += r.second
        }
        return SyncOutcome(SyncState(hub, cursor, clock()), SyncResult(pushed, pulled, first))
    }

    // ---- settling -------------------------------------------------------------------------------

    private suspend fun writeRemote(r: AppRecord) {
        val live = !r.deleted && r.data != null
        store.writeRemote(r.collection, r.id, if (live) r.data else null)
        if (live) store.setRow(SyncRow(r.collection, r.id, r.rev, dirty = false, gone = false, changedAt = clock()))
        else store.dropRow(r.collection, r.id)
    }

    /** A record that exists here (or was deleted here) against the Hub's. Returns the change to send, or null. */
    private suspend fun settle(r: AppRecord, row: SyncRow?): RecordChange? {
        val local = if (row?.gone == true) null else store.get(r.collection, r.id)
        val live = !r.deleted && r.data != null
        val res = merge.resolve(r.collection, Side(local, row?.changedAt ?: 0), Side(if (live) r.data else null, r.updatedAt))
        val changedAt = row?.changedAt ?: clock()
        return when (res) {
            Resolution.Remote -> {
                writeRemote(r)
                null
            }
            Resolution.Delete -> {
                if (!live) {
                    // Both sides agree it's gone.
                    store.writeRemote(r.collection, r.id, null)
                    store.dropRow(r.collection, r.id)
                    null
                } else {
                    store.setRow(SyncRow(r.collection, r.id, r.rev, dirty = true, gone = true, changedAt = changedAt))
                    RecordChange(r.collection, r.id, baseRev = r.rev, deleted = true)
                }
            }
            is Resolution.Local -> {
                store.writeMerged(r.collection, r.id, res.data)
                store.setRow(SyncRow(r.collection, r.id, r.rev, dirty = true, gone = false, changedAt = changedAt))
                RecordChange(r.collection, r.id, baseRev = r.rev, data = res.data)
            }
        }
    }

    // ---- push -----------------------------------------------------------------------------------

    private class Pending(val row: SyncRow, val change: RecordChange)

    private suspend fun push(): Int {
        // In a fixed order (collection, id), so that both clients send the same batches.
        val rows = store.dirtyRows().filter { syncs(it.collection) }.sortedWith(compareBy<SyncRow> { it.collection }.thenBy { it.id })
        var pushed = 0
        for (chunk in rows.chunked(batch)) {
            var changes = ArrayList<Pending>()
            for (row in chunk) {
                val data = if (row.gone) null else store.get(row.collection, row.id)
                if (data == null && row.rev == 0L) {
                    store.dropRow(row.collection, row.id) // created and removed before it reached the Hub
                    continue
                }
                changes += Pending(
                    row,
                    if (data == null) RecordChange(row.collection, row.id, baseRev = row.rev, deleted = true)
                    else RecordChange(row.collection, row.id, baseRev = row.rev, data = data),
                )
            }
            // Two rounds at most: what the local side won in a conflict is sent again on top of the Hub's rev.
            var round = 0
            while (round < 2 && changes.isNotEmpty()) {
                val res = records.push(changes.map { it.change }, force = round == 1)
                val sent = changes.associateBy { RecordKey(it.row.collection, it.row.id) }
                for (a in res.applied) {
                    val c = sent[RecordKey(a.collection, a.id)] ?: continue
                    val now = store.row(a.collection, a.id)
                    val again = now != null && now.changedAt != c.row.changedAt // changed again while sending
                    if (c.row.gone && !again) store.dropRow(a.collection, a.id)
                    else store.setRow(
                        c.row.copy(
                            rev = a.rev,
                            dirty = again,
                            gone = if (again) now?.gone ?: false else false,
                            changedAt = now?.changedAt ?: c.row.changedAt,
                        ),
                    )
                    pushed++
                }
                val retry = ArrayList<Pending>()
                for (r in res.conflicts) {
                    val c = sent[RecordKey(r.collection, r.id)] ?: continue
                    val change = settle(r, c.row) ?: continue
                    retry += Pending(store.row(r.collection, r.id) ?: c.row.copy(rev = r.rev), change)
                }
                changes = retry
                round++
            }
        }
        return pushed
    }

    // ---- pull -----------------------------------------------------------------------------------

    private suspend fun pages(since: Long, onPage: suspend (List<AppRecord>, Boolean) -> Unit): Long {
        var cursor = since
        while (true) {
            val page = records.pull(cursor, pageSize)
            onPage(page.records, page.full)
            cursor = page.cursor
            if (!page.more) return cursor
        }
    }

    private suspend fun pull(since: Long): Pair<Long, Int> {
        var pulled = 0
        var full = false
        val seen = HashSet<RecordKey>()
        val cursor = pages(since) { list, isFull ->
            if (isFull) full = true
            for (r in list) {
                if (full) seen += RecordKey(r.collection, r.id)
                if (!syncs(r.collection)) continue
                val row = store.row(r.collection, r.id)
                if (row?.dirty == true) continue // changed here: the next push settles it
                if (row != null && row.rev == r.rev) continue // our own write coming back
                writeRemote(r)
                pulled++
            }
        }
        if (full) {
            // A complete copy (this device was away for months): what the Hub no longer has is gone.
            for (row in store.rows()) {
                if (!syncs(row.collection) || row.dirty || row.rev == 0L || RecordKey(row.collection, row.id) in seen) continue
                store.writeRemote(row.collection, row.id, null)
                store.dropRow(row.collection, row.id)
                pulled++
            }
        }
        return cursor to pulled
    }

    // ---- first sync -----------------------------------------------------------------------------

    /** Everything from the Hub, then each local record settled against it by id. */
    private suspend fun firstSync(): Pair<Long, Int> {
        val remote = LinkedHashMap<RecordKey, AppRecord>()
        val cursor = pages(0) { list, _ ->
            for (r in list) if (syncs(r.collection)) remote[RecordKey(r.collection, r.id)] = r
        }
        firstSyncHook?.invoke(remote, store)
        var pulled = 0
        val now = clock()
        val local = HashSet<RecordKey>()
        for (c in store.collections) {
            for (rec in store.all(c)) {
                val k = RecordKey(c, rec.id)
                local += k
                val r = remote[k]
                val row = store.row(c, rec.id)
                if (r == null) {
                    store.setRow(SyncRow(c, rec.id, 0, dirty = true, gone = false, changedAt = row?.changedAt?.takeIf { it != 0L } ?: now))
                    continue
                }
                val change = settle(r, row ?: SyncRow(c, rec.id, r.rev, dirty = true, gone = false, changedAt = 0))
                if (change == null) pulled++
            }
        }
        for ((k, r) in remote) {
            if (k in local || r.deleted || r.data == null) continue
            val row = store.row(r.collection, r.id)
            if (row != null && row.dirty && row.gone) {
                // Deleted here before the first sync: the removal against the Hub's copy.
                if (settle(r, row) == null) pulled++
                continue
            }
            writeRemote(r)
            pulled++
        }
        // Rows of records that are neither here nor on the Hub.
        for (row in store.rows()) {
            if (row.dirty || !syncs(row.collection)) continue
            val k = RecordKey(row.collection, row.id)
            if (k !in local && k !in remote) store.dropRow(row.collection, row.id)
        }
        return cursor to pulled
    }
}

/** A RecordStore in memory: for tests, and as a reference for writing one. */
class MemoryRecordStore(override val collections: List<String>) : RecordStore {
    val data = LinkedHashMap<RecordKey, JsonObject>()
    val bookkeeping = LinkedHashMap<RecordKey, SyncRow>()

    override suspend fun get(collection: String, id: String) = data[RecordKey(collection, id)]
    override suspend fun all(collection: String) = data.filterKeys { it.collection == collection }.map { (k, v) -> LocalRecord(k.id, v) }
    override suspend fun writeRemote(collection: String, id: String, data: JsonObject?) {
        if (data == null) this.data.remove(RecordKey(collection, id)) else this.data[RecordKey(collection, id)] = data
    }
    override suspend fun writeMerged(collection: String, id: String, data: JsonObject) {
        this.data[RecordKey(collection, id)] = data
    }
    override suspend fun row(collection: String, id: String) = bookkeeping[RecordKey(collection, id)]
    override suspend fun rows() = bookkeeping.values.toList()
    override suspend fun dirtyRows() = bookkeeping.values.filter { it.dirty }
    override suspend fun setRow(row: SyncRow) {
        bookkeeping[RecordKey(row.collection, row.id)] = row
    }
    override suspend fun dropRow(collection: String, id: String) {
        bookkeeping.remove(RecordKey(collection, id))
    }

    /** What the app does when the user saves a record. */
    suspend fun save(collection: String, id: String, d: JsonObject, now: Long = System.currentTimeMillis()) {
        data[RecordKey(collection, id)] = d
        markChanged(collection, id, now)
    }

    /** What the app does when the user deletes a record. */
    suspend fun remove(collection: String, id: String, now: Long = System.currentTimeMillis()) {
        data.remove(RecordKey(collection, id))
        markDeleted(collection, id, now)
    }
}
