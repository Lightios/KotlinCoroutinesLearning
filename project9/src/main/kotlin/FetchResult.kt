package org.example

sealed interface FetchResult {
    data class Success(
        val id: Int,
        val dataTag: String,
        val result: Int,
    ): FetchResult

    data class Error(
        val reason: String
    ): FetchResult
}
