package me.zdziszkee.database.frontend

class SqlException(
    message: String,
    position: Int? = null,
    cause: Throwable? = null,
) : RuntimeException(if (position == null) message else "$message (at position $position)", cause)
