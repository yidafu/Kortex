package dev.yidafu.kortex.common.crypto

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/*
 * sha256Hex 负字节行常驻锚（2026-11-14 P3 收口批——同型对照行）：
 * Byte 有符号 → 无符号掩码两位小写 hex（toString(16) 出 "-xx" 假和 / String.format("%02x") 符号
 * 扩展出 8 位——两坑同源实证；MigrationRunner checksum 同型算法私有实现，行为面由 IT 承载）。
 * CryptoBox 全语义用例（构造 fail-fast / 往返 / decrypt fail-closed / IV 随机）承载 = kortex-intake
 * IntakeAuthPureTest，本文件不重复。
 */
class CryptoBoxPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("sha256Hex 已知向量——空串与 abc 标准向量逐字对齐") {
            CryptoBox.sha256Hex(ByteArray(0)) shouldBe "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
            CryptoBox.sha256Hex("abc".toByteArray()) shouldBe
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        }

        test("sha256Hex 负字节——输出恒 64 位两位小写 hex 无符号扩展") {
            val digest = CryptoBox.sha256Hex(ByteArray(64) { it.toByte() }) // 高位负字节全谱
            digest.length shouldBe 64
            digest shouldBe digest.lowercase()
            digest.none { it == '-' }.shouldBe(true, "无 '-xx' 假和")
            digest.none { it in 'g'..'z' }.shouldBe(true, "纯十六进制字符域")
        }
    })
