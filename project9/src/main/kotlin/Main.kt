package org.example

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime

fun List<FakeSource>.createCurrentPriceJobs(scope: CoroutineScope, semaphore: Semaphore): List<Deferred<FetchResult>> {
    return this.map { source ->
        scope.async(start = CoroutineStart.LAZY) {
            val startMark = TimeSource.Monotonic.markNow()
            println("[Current Price] ${source.id} starting...")
            var permitMark: TimeSource.Monotonic.ValueTimeMark? = null

            var outcome = "unknown"
            try {
                semaphore.withPermit {
                    permitMark = TimeSource.Monotonic.markNow()
                    println("[Current Price] ${source.id} got permit, waited for ${(permitMark - startMark)}, activating the fake connection")

                    try {
                        val res = fetch(source)
                        outcome = "finished"
                        res
                    } finally {
                        withContext(NonCancellable) {
                            println("Cleaning up the connection")
                            delay(0.5.seconds) // simulate closing
                            println("Closed")
                        }
                    }
                }
            } catch (e: RemoteSourceException) {
                outcome = "failed"
                FetchResult.Error(e.message ?: "Unknown error")
            } catch (e: CancellationException) {
                outcome = "cancelled"
                throw e
            } finally {
                val finishMark = TimeSource.Monotonic.markNow()
                permitMark?.let {
                    println("[Current Price] ${source.id} final state: $outcome in ${(finishMark - it)}")
                }
            }
        }
    }
}

fun List<FakeSource>.runRegularJobs(scope: CoroutineScope, semaphore: Semaphore): List<Deferred<FetchResult>> {
    return this.map { source ->
        scope.async {
            val startMark = TimeSource.Monotonic.markNow()
            println("${source.id} starting...")

            semaphore.withPermit {
                var outcome = "unknown"
                val permitMark = TimeSource.Monotonic.markNow()
                try {
                    println("${source.id} got permit, waited for ${(permitMark - startMark)}")

                    val res = fetch(source)
                    outcome = "finished"
                    res

                } catch (e: RemoteSourceException) {
                    outcome = "failed"
                    throw e
                } catch (e: CancellationException) {
                    outcome = "cancelled"
                    throw e
                } finally {
                    val finishMark = TimeSource.Monotonic.markNow()
                    println("${source.id} final state: $outcome in ${(finishMark - (permitMark))}")
                }
            }
        }

    }
}

suspend fun getCurrentPriceRace(
    currentPriceJobs: List<Deferred<FetchResult>>,
    logResults: MutableList<String>,
): FetchResult {
    val raceStartMark = TimeSource.Monotonic.markNow()

    currentPriceJobs.forEach {
        it.start()
    }

    val remaining = currentPriceJobs.toMutableList()
    lateinit var res: Pair<Int, FetchResult>

    while (remaining.isNotEmpty()) {
        res = select {
            remaining.forEachIndexed { id, deferred ->
                deferred.onAwait {
                    id to it
                }
            }
        }

        if (res.second is FetchResult.Error) {
            remaining.removeAt(res.first)
        } else {
            break
        }
    }
    val answerMark = TimeSource.Monotonic.markNow()

    currentPriceJobs.forEach {
        it.cancel()
    }

    currentPriceJobs.joinAll()

    val raceEndMark = TimeSource.Monotonic.markNow()
    logResults.add("Race: answer after ${answerMark - raceStartMark}, fully cleaned up after ${raceEndMark - raceStartMark}")
    return res.second
}


suspend fun getCurrentPriceBaseline(
    currentPriceJobs: List<Deferred<FetchResult>>,
    logResults: MutableList<String>,
): FetchResult {
    val raceStartMark = TimeSource.Monotonic.markNow()
    currentPriceJobs.forEach {
        it.start()
    }

    val all = currentPriceJobs.awaitAll()
    val result = all.firstOrNull { it is FetchResult.Success } ?: all.first()

    val raceEndMark = TimeSource.Monotonic.markNow()
    logResults.add("Baseline duration: ${raceEndMark - raceStartMark}")
    return result
}

suspend fun getCurrentPriceQuorum(
    currentPriceJobs: List<Deferred<FetchResult>>,
    logResults: MutableList<String>,
): FetchResult {
    val raceStartMark = TimeSource.Monotonic.markNow()

    currentPriceJobs.forEach {
        it.start()
    }

    val remaining = currentPriceJobs.toMutableList()
    val finished = mutableListOf<FetchResult>()

    while (remaining.isNotEmpty()) {
        val res: Pair<Int, FetchResult> = select {
            remaining.forEachIndexed { id, deferred ->
                deferred.onAwait {
                    id to it
                }
            }
        }

        remaining.removeAt(res.first)

        if (res.second is FetchResult.Success) {
            finished.add(res.second)

            if (finished.size >= 2) {
                break
            }
        }
    }

    val answerMark = TimeSource.Monotonic.markNow()

    currentPriceJobs.forEach {
        it.cancel()
    }

    currentPriceJobs.joinAll()

    val raceEndMark = TimeSource.Monotonic.markNow()
    logResults.add("Quorum: answer after ${answerMark - raceStartMark}, fully cleaned up after ${raceEndMark - raceStartMark}")

    return if (finished.size >= 2) {
        finished.first()
    } else {
        FetchResult.Error("Quorum not reached: ${finished.size} of 2 mirrors succeeded")
    }
}


const val N = 5
const val CALLS_NUMBER = 20
const val SEED = 158




fun main() = runBlocking {
    val random = Random(SEED)
    val semaphore = Semaphore(N)
    val resultLogs = mutableListOf<String>()

    val regularSources = List(CALLS_NUMBER) {
        FakeSource(
            id = it,
            latency = random.nextInt(1, 4),
            willFail = random.nextInt(0, 101) < 30,
            dataToFetch[it % dataToFetch.size],
            result = random.nextInt(),
        )
    }

    val currentPriceSources = List(3) {
        FakeSource(
            id = it,
            latency = random.nextInt(4, 10),
            willFail = random.nextInt(0, 101) < 30,
            "current_price",
            result = random.nextInt(30, 60),
        )
    }

    val results = mutableListOf<FetchResult>()

    val time = measureTime {
        supervisorScope {
            val currentPriceJobs = currentPriceSources.createCurrentPriceJobs(this, semaphore)
//            val currentPrice = async { getCurrentPriceBaseline(currentPriceJobs, resultLogs) }
//            val currentPrice = async { getCurrentPriceRace(currentPriceJobs, resultLogs) }
            val currentPrice = async { getCurrentPriceQuorum(currentPriceJobs, resultLogs) }

            delay(1.seconds) // wait for current price jobs to fire
            val regularJobs = regularSources.runRegularJobs(this, semaphore)


            regularJobs.forEach { job ->
                val result: FetchResult = try {
                    job.await()
                } catch (e: RemoteSourceException) {
                    FetchResult.Error(
                        e.message.toString(),
                    )
                }

                results.add(result)
            }

            println(results.toString())
            println(currentPrice.await())
        }
    }

    println("For N equals $N, measured time is $time")
    resultLogs.forEach { println(it) }
}