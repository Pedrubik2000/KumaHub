package kumahub.srs

class SqlConstraintException(cause: Throwable? = null) : RuntimeException(cause)

interface SqlRow {
    val columnCount: Int
    fun name(i: Int): String
    fun isNull(i: Int): Boolean
    fun long(i: Int): Long
    fun int(i: Int): Int
    fun double(i: Int): Double
    fun string(i: Int): String

    fun value(i: Int): Any?
}

interface SqlDb {
    fun exec(sql: String, args: Array<Any?> = emptyArray())
    fun <T> query(sql: String, args: Array<Any?> = emptyArray(), row: (SqlRow) -> T): List<T>
    fun <T> tx(block: () -> T): T
    fun close()
}
