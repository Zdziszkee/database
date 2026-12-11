package me.zdziszkee.database.api

import me.zdziszkee.database.frontend.syntax.Statement
import me.zdziszkee.database.storage.Value

class Prepared internal constructor(
    private val database: Database,
    private val statement: Statement,
    val parameterCount: Int,
) {
    fun execute(vararg arguments: Value): Query = database.executePrepared(statement, parameterCount, arguments.toList())
}
