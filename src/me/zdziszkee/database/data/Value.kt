package me.zdziszkee.database.data

sealed interface Value {
    data class IntValue(
        val value: Int,
    ) : Value {
        override fun toString(): String = value.toString()
    }

    data class TextValue(
        val value: String,
    ) : Value {
        override fun toString(): String = value
    }

    data class BoolValue(
        val value: Boolean,
    ) : Value {
        override fun toString(): String = value.toString()
    }

    data object NullValue : Value {
        override fun toString(): String = "NULL"
    }
}
