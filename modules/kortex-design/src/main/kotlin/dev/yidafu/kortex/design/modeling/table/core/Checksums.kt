package dev.yidafu.kortex.design.modeling.table.core

import java.security.MessageDigest

/** sha256 十六进制（变更集 checksum；负字节坑口径同 Liquibase 侧任何 byte→hex 落点：先 and 0xFF）*/
object Checksums {
    fun sha256Hex(content: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(content.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}
