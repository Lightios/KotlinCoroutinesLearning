package org.example

import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.seconds

data class FakeSource(
    val id: Int,
    val latency: Int,
    val willFail: Boolean,
    val dataTag: String,
    val result: Int,
) {
    val isCurrentPrice
        get() = dataTag == "current_price"
}

class RemoteSourceException(message: String): Exception(message)

suspend fun fetch(source: FakeSource): FetchResult {
    delay(source.latency.seconds)

    if (source.willFail)
        throw RemoteSourceException("Remote source didn't respond.")

    return FetchResult.Success(
        source.id,
        source.dataTag,
        source.result,
    )
}


val dataToFetch = listOf(
    "percentage",
    "weather",
    "time",
    "temperature",
    "salary",
    "humidity",
    "pressure",
)