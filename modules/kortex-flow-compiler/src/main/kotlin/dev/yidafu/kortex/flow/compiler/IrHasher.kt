package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import java.security.MessageDigest
import kotlinx.serialization.json.Json

/**
 * ir_hash 编译确定性锚（FL9：同 XML + 同编译器版本 → 同 ir_hash，跨 JVM 稳定）。
 *
 * hash 输入 = IR 的规范 JSON 序列化（encodeDefaults 钉显式——schema 缺省值演进时 hash 随实值走；
 * kotlinx 字段序 = 声明序，节点 / 边 = 文档序 → 同 XML 序列化字节序确定）；
 * SHA-256 小写十六进制 64 位。布局不进 IR → DI 变化不影响 hash（执行语义不变即同 hash）。
 */
internal object IrHasher {
    private val canonicalJson = Json { encodeDefaults = true }

    fun hash(ir: ProcessIr): String {
        val payload = canonicalJson.encodeToString(ProcessIr.serializer(), ir)
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.encodeToByteArray())
        return digest.joinToString("") { byte -> (byte.toInt() and HEX_MASK).toString(RADIX_HEX).padStart(2, '0') }
    }

    private const val HEX_MASK = 0xFF

    private const val RADIX_HEX = 16
}
