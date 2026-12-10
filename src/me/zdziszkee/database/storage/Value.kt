package me.zdziszkee.database.storage

sealed interface Value {
    data class Int(
        val value: kotlin.Int,
    ) : Value {
        override fun toString(): String = value.toString()
    }

    data class Text(
        val value: String,
    ) : Value {
        override fun toString(): String = value
    }

    data class Bool(
        val value: Boolean,
    ) : Value {
        override fun toString(): String = value.toString()
    }

    data object Null : Value {
        override fun toString(): String = "NULL"
    }
}
