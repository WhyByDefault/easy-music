import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.partition.PendingPlayEvent
import app.easymusic.android.partition.PlayEventStatus
import app.easymusic.android.playhistory.HttpPlayEventApiClient
import app.easymusic.android.playhistory.PlayEventSubmission
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.session.ApiCallResult
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files

fun main() {
    val root = Files.createTempDirectory("play-event-outbox-").toFile()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    var phase = 0
    val bodies = mutableListOf<String>()
    server.createContext("/v1/history/events") { exchange ->
        exchange.use {
            bodies.add(it.requestBody.bufferedReader().readText())
            val (status, data) = when (++phase) {
                1 -> 503 to """{"status":503,"code":"not_ready"}"""
                2 -> 409 to """{"status":409,"code":"track_delisted","detail":"下架","requestId":"local-check","errors":[{"field":"events[1].trackId","code":"track_delisted","detail":"字段不匹配"}]}"""
                3 -> 409 to """{"status":409,"code":"track_delisted","detail":"下架","requestId":"local-check","errors":[{"field":"events[1].playedAt","code":"track_delisted","detail":"下架后"}]}"""
                4 -> 200 to """{"accepted":0,"deduplicated":1}"""
                else -> 200 to """{"accepted":1,"deduplicated":0}"""
            }
            val bytes = data.toByteArray()
            it.sendResponseHeaders(status, bytes.size.toLong())
            it.responseBody.write(bytes)
        }
    }
    server.start()
    try {
        val address = (ServerAddress.parse("http://127.0.0.1:${server.address.port}") as ServerAddressResult.Valid).address
        val transport = HttpPlayEventApiClient()
        val a = PartitionKey("fixture-server-a", "fixture-a")
        val b = PartitionKey("fixture-server-a", "fixture-b")
        val one = PendingPlayEvent("one", "a".repeat(64), "2026-12-20T00:00:00Z", 17000)
        val two = PendingPlayEvent("two", "b".repeat(64), "2026-12-20T00:01:00Z", 30500)
        val three = PendingPlayEvent("three", "c".repeat(64), "2026-12-20T00:02:00Z", 31000)
        fun submit(events: List<PendingPlayEvent>) =
            transport.submit(address, address.cleartextOriginKey, "fixture-local", events.map {
                PlayEventInput(it.eventId, it.trackId, it.playedAtUtc)
            })
        var partition = PartitionStorage(root)
        check(partition.storePlayEvent(a, one))
        check(partition.storePlayEvent(a, two))
        check(partition.storePlayEvent(a, one))
        check(!partition.storePlayEvent(a, one.copy(trackId = two.trackId)))
        val first = partition.claimPlayEventBatch(a, 100)
        check(submit(first) is ApiCallResult.Failure)
        partition = PartitionStorage(root)
        check(partition.storePlayEvent(a, three))
        check(partition.storePlayEvent(b, one))
        val replay = partition.claimPlayEventBatch(a, 100)
        check(replay == first)
        check(submit(replay) is ApiCallResult.Failure)
        check(partition.claimPlayEventBatch(a, 100) == first)
        val rejected = (submit(replay) as ApiCallResult.Success).value as PlayEventSubmission.RejectedRows
        check(rejected.reasons == mapOf(1 to "track_delisted"))
        check(bodies[0] == bodies[1] && bodies[1] == bodies[2])
        check(partition.finishPlayEventBatch(a, replay, rejected.reasons))
        val remaining = partition.claimPlayEventBatch(a, 100)
        check(remaining.map { it.eventId } == listOf("one"))
        val receipt = (submit(remaining) as ApiCallResult.Success).value as PlayEventSubmission.Received
        check(receipt.receipt.deduplicated == 1)
        check(partition.finishPlayEventBatch(a, remaining))
        val next = partition.claimPlayEventBatch(a, 100)
        check(next.map { it.eventId } == listOf("three"))
        check(submit(next) is ApiCallResult.Success)
        check(partition.finishPlayEventBatch(a, next))
        check(partition.readPlayEventEntries(a).map { it.status } ==
            listOf(PlayEventStatus.CONFIRMED, PlayEventStatus.FAILED, PlayEventStatus.CONFIRMED))
        check(partition.readPendingEvents(b).single() == one)
        println("PlayEventOutboxCheck PASSED（回环 HTTP、重启原批次重放、明确拒绝、原账号隔离）")
    } finally {
        server.stop(0)
        root.deleteRecursively()
    }
}
