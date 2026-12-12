package me.zdziszkee.database.storage

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import java.math.BigDecimal
import java.nio.charset.StandardCharsets

sealed interface Value {
    data class Integer(
        val value: Long,
    ) : Value {
        override fun toString(): String = value.toString()
    }

    data class Text(
        val value: String,
    ) : Value {
        override fun toString(): String = value
    }

    data class Boolean(
        val value: kotlin.Boolean,
    ) : Value {
        override fun toString(): String = value.toString()
    }

    data object Null : Value {
        override fun toString(): String = "NULL"
    }

    class Decimal(
        val value: BigDecimal,
    ) : Value {
        override fun equals(other: Any?): kotlin.Boolean = other is Decimal && value.compareTo(other.value) == 0

        override fun hashCode(): Int = normalize().hashCode()

        override fun toString(): String = normalize().toPlainString()

        private fun normalize(): BigDecimal =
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

    class Real(
        val value: Double,
    ) : Value {
        override fun equals(other: Any?): kotlin.Boolean = other is Real && value.compareTo(other.value) == 0

        override fun hashCode(): Int = normalized().hashCode()

        override fun toString(): String = value.toString()

        private fun normalized(): Double = if (value == 0.0) 0.0 else value
    }

    class Blob(
        val value: ByteArray,
    ) : Value {
        override fun equals(other: Any?): kotlin.Boolean = other is Blob && value.contentEquals(other.value)

        override fun hashCode(): Int = value.contentHashCode()

        override fun toString(): String = String(value, StandardCharsets.ISO_8859_1)
    }
}
