package org.example

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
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

suspend fun regularJobs() = {

}


const val N = 5
const val CALLS_NUMBER = 20
const val SEED = 158

fun main() = runBlocking {
    val random = Random(SEED)
    val semaphore = Semaphore(N)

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
            latency = random.nextInt(1, 4),
            willFail = random.nextInt(0, 101) < 30,
            "current_price",
            result = random.nextInt(30, 60),
        )
    }

    val results = mutableListOf<FetchResult>()

    val time = measureTime {
        supervisorScope {
            val currentPriceJobs = currentPriceSources.map { source ->
                async(start = CoroutineStart.LAZY) {
                    val startMark = TimeSource.Monotonic.markNow()
                    println("[Current Price] ${source.id} starting...")

                    semaphore.withPermit {
                        val permitMark = TimeSource.Monotonic.markNow()
                        println("[Current Price] ${source.id} got permit, waited for ${(permitMark - startMark)}, activating the fake connection")

                        var outcome = ""

                        try {
                            val res = fetch(source)
                            outcome = "finished"
                            res
                        } catch (e: RemoteSourceException) {
                            outcome = "failed"
                            FetchResult.Error(e.toString())
                        } catch (e: CancellationException) {
                            outcome = "cancelled"
                            throw e
                        } finally {
                            withContext(NonCancellable) {
                                println("Cleaning up the connection")
                                delay(0.5.seconds) // simulate closing
                                println("Closed")
                            }

                            val finishMark = TimeSource.Monotonic.markNow()
                            println("[Current Price] ${source.id} final state: $outcome in ${(finishMark - permitMark)}")
                        }
                    }
                }
            }

            val regularJobs = regularSources.map { source ->
                async {
                    val startMark = TimeSource.Monotonic.markNow()
                    var permitMark: TimeSource.Monotonic.ValueTimeMark? = null
                    println("${source.id} starting...")

                    var outcome = ""
                    try {
                        semaphore.withPermit {
                            permitMark = TimeSource.Monotonic.markNow()
                            println("${source.id} got permit, waited for ${(permitMark - startMark)}")

                            val res = fetch(source)
                            outcome = "finished"
                            res
                        }
                    } catch (e: RemoteSourceException) {
                        outcome = "failed"
                        throw e
                    } catch (e: CancellationException) {
                        outcome = "cancelled"
                        throw e
                    } finally {
                        val finishMark = TimeSource.Monotonic.markNow()
                        println("${source.id} final state: $outcome in ${(finishMark - (permitMark ?: TimeSource.Monotonic.markNow()))}")
                    }
                }
            }


            val currentPrice = async {
                delay(2.seconds)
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


                currentPriceJobs.forEach {
                    it.cancel()
                }

                currentPriceJobs.joinAll()

                res.second
            }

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
}