package com.personaltrack.data.db

/**
 * One trip's stored points matching a query, summarised: how many, and the first and last timestamps. Backs the global
 * map's streamed load ([TripDao.getTripSpans]): it reads the trips one at a time between these bounds, and a trip whose
 * span is unchanged reuses its cached geometry. Not an entity: a Room result row.
 */
data class TripSpan(val tripId: Long, val count: Int, val firstTs: Long, val lastTs: Long)
