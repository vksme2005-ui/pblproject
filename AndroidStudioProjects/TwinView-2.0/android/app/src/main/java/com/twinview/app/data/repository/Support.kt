package com.twinview.app.data.repository

import com.twinview.app.domain.result.AppError
import com.twinview.app.domain.result.AppResult
import com.twinview.app.domain.result.flatMap

/** PostgREST returns arrays; a single-row operation that returns nothing means RLS hid the row. */
internal inline fun <D, T> AppResult<List<D>>.single(map: (D) -> T?): AppResult<T> = flatMap { rows ->
    rows.firstOrNull()?.let(map)?.let { AppResult.Success(it) } ?: AppResult.Failure(AppError.NotFound)
}

internal inline fun <D, T> AppResult<List<D>>.many(map: (D) -> T?): AppResult<List<T>> = flatMap { rows ->
    AppResult.Success(rows.mapNotNull(map))
}

internal fun requireUser(uid: String?): AppResult<String> =
    uid?.let { AppResult.Success(it) } ?: AppResult.Failure(AppError.Unauthorized)
