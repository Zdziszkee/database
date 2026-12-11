package me.zdziszkee.database.frontend

sealed interface Type {
    data object INTEGER : Type {
        override fun toString(): String = "INT"
    }

    data object TEXT : Type {
        override fun toString(): String = "TEXT"
    }

    data object BOOLEAN : Type {
        override fun toString(): String = "BOOL"
    }

    data object REAL : Type {
        override fun toString(): String = "REAL"
    }

    data object DATE : Type {
        override fun toString(): String = "DATE"
    }

    data object TIME : Type {
        override fun toString(): String = "TIME"
    }

    data object TIMESTAMP : Type {
        override fun toString(): String = "TIMESTAMP"
    }

    data class VARCHAR(
        val length: Int? = null,
    ) : Type {
        override fun toString(): String {
            val [length] = this
            return if (length == null) {
                "VARCHAR"
            } else {
                "VARCHAR($length)"
            }
        }
    }

    data class CHARACTER(
        val length: Int = 1,
    ) : Type {
        override fun toString(): String = "CHAR($length)"
    }

    data class DECIMAL(
        val precision: Int = 10,
        val scale: Int = 0,
    ) : Type {
        override fun toString(): String {
            val [precision, scale] = this
            return "DECIMAL($precision,$scale)"
        }
    }
}
