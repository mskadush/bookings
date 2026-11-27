package booking

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import java.time.Clock
import java.time.LocalDate

/** Sits in front of the confirm route: a branch with its waiting room on takes no direct confirms. */
interface ConfirmGate {
    /** Throws 429 `waiting_room` when the room of [branchId] is on. */
    suspend fun before(branchId: Long)

    /** Runs a confirm attempt and counts it, and a 409 `slot_taken` as a conflict. */
    suspend fun <T> observe(branchId: Long, attempt: suspend () -> T): T

    companion object {
        /** No waiting room: every confirm goes straight through. Tier 1 behaviour. */
        val OPEN = object : ConfirmGate {
            override suspend fun before(branchId: Long) = Unit

            override suspend fun <T> observe(branchId: Long, attempt: suspend () -> T): T = attempt()
        }
    }
}

/** A customer's place with a branch's waiting room. */
@Serializable
data class RoomStatus(val active: Boolean, val state: String, val position: Long? = null, val hold: Admission? = null)

/** What the customer wants once in the room. */
@Serializable
class JoinBody(val typeId: Long, val day: String)

/** The waiting room as the routes see it. The controller and admission live in [RoomRunner]. */
class WaitingRoom(private val store: RoomStore) : ConfirmGate {
    override suspend fun before(branchId: Long) {
        if (blocking { store.active(branchId) }) throw ApiError(HttpStatusCode.TooManyRequests, "waiting_room")
    }

    override suspend fun <T> observe(branchId: Long, attempt: suspend () -> T): T {
        blocking { store.hit(branchId, Hit.ATTEMPT) }
        try {
            return attempt()
        } catch (e: ApiError) {
            if (e.code == "slot_taken") blocking { store.hit(branchId, Hit.CONFLICT) }
            throw e
        }
    }

    /** Counts one picker view of the branch. */
    fun viewed(branchId: Long) = store.hit(branchId, Hit.VIEW)

    /** Joins the queue. Only while the room is on; otherwise the customer books directly. */
    fun join(branchId: Long, subject: String, want: Want): RoomStatus {
        if (!store.active(branchId)) throw ApiError(HttpStatusCode.Conflict, "waiting_room_off")
        store.join(branchId, subject, want)
        return status(branchId, subject)
    }

    /** Admitted (with the hold to confirm), queued (with the place) or neither. */
    fun status(branchId: Long, subject: String): RoomStatus {
        val active = store.active(branchId)
        val hold = store.admitted(branchId, subject)
        val position = store.position(branchId, subject)
        return when {
            hold != null -> RoomStatus(active, "ADMITTED", hold = hold)
            position != null -> RoomStatus(active, "QUEUED", position)
            else -> RoomStatus(active, "NOT_QUEUED")
        }
    }
}

/** Counts every picker view of a branch before asking the real cache. */
class CountingCache(private val inner: FreeTimesCache, private val room: WaitingRoom) : FreeTimesCache {
    override suspend fun get(
        branchId: Long,
        typeId: Long,
        day: LocalDate,
        load: suspend () -> FreeTimesResponse,
    ): FreeTimesResponse {
        blocking { room.viewed(branchId) }
        return inner.get(branchId, typeId, day, load)
    }
}

/** Waiting-room routes for customers: join, look at my place, confirm the hold I was given. */
fun Route.waitingRoomRoutes(db: Db, clock: Clock, room: WaitingRoom) {
    post("/branches/{id}/waiting-room") {
        val who = call.caller()
        val branchId = call.long("id")
        val body = call.receive<JoinBody>()
        val want = Want(body.typeId, LocalDate.parse(body.day))
        call.respond(
            blocking {
                db.ensureCustomer(who)
                room.join(branchId, who.subject, want)
            },
        )
    }
    get("/branches/{id}/waiting-room") {
        val who = call.caller()
        val branchId = call.long("id")
        call.respond(blocking { room.status(branchId, who.subject) })
    }
    post("/holds/{id}/confirm") {
        val who = call.caller()
        val id = call.long("id")
        val body = call.receive<VersionBody>()
        call.respond(blocking { db.confirmHold(clock, id, body.version, who.subject) })
    }
}
