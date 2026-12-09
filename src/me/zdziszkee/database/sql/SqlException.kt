package me.zdziszkee.database.sql

class SqlException(
    message: String,
    val position: Int? = null,
) : RuntimeException(if (position == null) message else "$message (at position $position)")
