package org.netpechu.app.crypto

/** Namespaced byte storage the Signal store sits on. The app backs it with SQLCipher; tests use [MemoryKv]. */
interface Kv {
    fun get(ns: String, key: String): ByteArray?
    fun put(ns: String, key: String, value: ByteArray)
    fun delete(ns: String, key: String)
    fun list(ns: String): List<Pair<String, ByteArray>>
}

class MemoryKv : Kv {
    private val map = sortedMapOf<String, ByteArray>()
    override fun get(ns: String, key: String) = map["$ns\u0000$key"]
    override fun put(ns: String, key: String, value: ByteArray) { map["$ns\u0000$key"] = value }
    override fun delete(ns: String, key: String) { map.remove("$ns\u0000$key") }
    override fun list(ns: String) = map.filterKeys { it.startsWith("$ns\u0000") }.map { (k, v) -> k.substringAfter('\u0000') to v }
}
