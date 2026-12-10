package me.zdziszkee.database.storage

data class Row(
    val values: List<Value>,
)

operator fun Row.get(index: Int): Value = values[index]
