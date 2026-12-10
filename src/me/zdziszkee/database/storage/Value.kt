package me.zdziszkee.database.storage

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import java.math.BigDecimal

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

    class Decimal(
        val value: BigDecimal,
    ) : Value {
        override fun equals(other: Any?): Boolean = other is Decimal && value.compareTo(other.value) == 0

        override fun hashCode(): kotlin.Int = normalized().hashCode()

        override fun toString(): String = normalized().toPlainString()

        private fun normalized(): BigDecimal =
            if (value.compareTo(BigDecimal.ZERO) == 0) {
                BigDecimal.ZERO
            } else {
                value.stripTrailingZeros()
            }
    }

    data class Date(
        val value: LocalDate,
    ) : Value {
        override fun toString(): String = value.toString()
    }

    data class Time(
        val value: LocalTime,
    ) : Value {
        override fun toString(): String = value.toString()
    }

    data class Timestamp(
        val value: LocalDateTime,
    ) : Value {
        override fun toString(): String = value.toString().replace('T', ' ')
    }
}
