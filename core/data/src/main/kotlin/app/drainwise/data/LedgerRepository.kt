package app.drainwise.data

import app.drainwise.domain.PowerEvent
import app.drainwise.domain.RangeQuery
import app.drainwise.domain.RangeReport
import app.drainwise.domain.RangeSpec
import app.drainwise.domain.ScreenTime
import app.drainwise.domain.Session
import app.drainwise.domain.SessionSplitter
import app.drainwise.domain.SessionStats
import app.drainwise.domain.SessionType
import app.drainwise.domain.Stats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class ChargingScreenReport(val sessions: Int, val elapsedMs: Long, val screenOnMs: Long, val pctGained: Int)

class LedgerRepository(private val dao: LedgerDao, private val usage: UsageSource) {
    private val mutex = Mutex()
    private val pending = ArrayList<SampleEntity>()
    private var openId: Long? = null
    private var openType: SessionType? = null
    private var lastLevel = -1
    private var lastPlugged: Boolean? = null

    fun sessionsFlow(): Flow<List<Session>> = dao.sessionsFlow().map { list -> list.map { it.toDomain() } }

    /**
     * Every ACTION_BATTERY_CHANGED or worker tick. Reconciles the plug state (in case a power broadcast
     * was missed while the app was dead) and buffers a sample only when the % or plug state changed.
     * Samples are written in batches to keep flash writes and wakeups low.
     */
    suspend fun onBattery(s: BatterySnapshot) = mutex.withLock {
        loadOpenLocked()
        if (openType != SessionSplitter.typeFor(s.plugged)) {
            transitionLocked(s.plugged, s)
            return@withLock
        }
        if (s.level != lastLevel || s.plugged != lastPlugged) {
            pending += s.toSample(openId ?: return@withLock)
            lastLevel = s.level
            lastPlugged = s.plugged
            if (pending.size >= BATCH) flushLocked()
        }
    }

    /** ACTION_POWER_CONNECTED / DISCONNECTED: the authoritative session boundary. */
    suspend fun onPowerEvent(plugged: Boolean, s: BatterySnapshot) = mutex.withLock {
        loadOpenLocked()
        transitionLocked(plugged, s.copy(plugged = plugged))
    }

    suspend fun onScreen(on: Boolean, at: Long) = dao.insertScreenEvent(ScreenEventEntity(atMillis = at, screenOn = on))

    suspend fun flush() = mutex.withLock { flushLocked() }

    private suspend fun loadOpenLocked() {
        if (openType != null) return
        dao.openSession()?.let { openId = it.id; openType = SessionType.valueOf(it.kind) }
        dao.lastSample()?.let { lastLevel = it.level; lastPlugged = it.plugged }
    }

    private suspend fun transitionLocked(plugged: Boolean, s: BatterySnapshot) {
        flushLocked()
        val open = dao.openSession()?.toDomain()
        val t = SessionSplitter.transition(open, PowerEvent(s.atMillis, plugged, s.level, s.chargeUah)) ?: return
        t.closed?.let { c ->
            val on = usage.screenOnMs(c.startMillis, c.endMillis!!)
            dao.updateSession(c.copy(screenOnMs = on).toEntity())
            // closing reading of the old session, so ranges and graphs end exactly at the plug-in
            pending += s.copy(plugged = !plugged).toSample(c.id)
        }
        val id = dao.insertSession(t.opened.toEntity())
        openId = id
        openType = t.opened.type
        pending += s.copy(plugged = plugged).toSample(id)
        lastLevel = s.level
        lastPlugged = plugged
        flushLocked()
    }

    /** Stamps each sample with the screen-on time since its session started, while the system events are fresh. */
    private suspend fun flushLocked() {
        if (pending.isEmpty()) return
        val out = ArrayList<SampleEntity>(pending.size)
        for ((sid, list) in pending.groupBy { it.sessionId }) {
            val session = dao.session(sid) ?: continue
            val events = usage.screenEvents(session.startMillis, list.maxOf { it.atMillis })
            list.mapTo(out) { it.copy(screenOnMs = ScreenTime.onMillis(events, session.startMillis, it.atMillis)) }
        }
        dao.insertSamples(out)
        pending.clear()
    }

    suspend fun stats(session: Session, now: Long, snap: BatterySnapshot?, capacityMah: Double?): SessionStats {
        val live = if (session.isOpen) usage.screenOnMs(session.startMillis, now) else 0
        return Stats.of(session, now, snap?.level ?: session.startLevel, snap?.chargeUah, live, capacityMah)
    }

    suspend fun samplesFor(sessionId: Long) = flush().let { dao.samplesForSession(sessionId) }

    suspend fun rangeReport(spec: RangeSpec, since: Long): RangeReport {
        flush()
        val hits = dao.sessionsSince(SessionType.DISCHARGE.name, since).mapNotNull { s ->
            RangeQuery.find(s.id, dao.samplesForSession(s.id).map { it.toDomain() }, spec)
        }
        return RangeReport(spec, hits.sortedByDescending { it.startMillis })
    }

    suspend fun chargingReport(since: Long, now: Long, currentLevel: Int): ChargingScreenReport {
        val list = dao.sessionsSince(SessionType.CHARGE.name, since).map { it.toDomain() }
        var elapsed = 0L
        var on = 0L
        var gained = 0
        for (s in list) {
            val end = s.endMillis ?: now
            elapsed += end - s.startMillis
            on += s.screenOnMs ?: usage.screenOnMs(s.startMillis, end)
            gained += ((s.endLevel ?: currentLevel) - s.startLevel).coerceAtLeast(0)
        }
        return ChargingScreenReport(list.size, elapsed, on, gained)
    }

    suspend fun learnedCapacityMah(): Double? = Stats.learnedCapacityMah(dao.allSessions().map { it.toDomain() })

    suspend fun prune(now: Long) {
        dao.pruneSamples(now - KEEP_MS)
        dao.pruneScreenEvents(now - KEEP_MS)
    }

    private fun BatterySnapshot.toSample(sessionId: Long) =
        SampleEntity(0, sessionId, atMillis, level, plugged, 0, currentRaw, chargeUah, tempDeciC, voltageMv)

    private companion object {
        const val BATCH = 5
        const val KEEP_MS = 180L * 24 * 3_600_000
    }
}
