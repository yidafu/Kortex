package dev.yidafu.kortex

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

/**
 * 装配入口：全平台唯一可执行产物；域实现经模块汇入，app 只做装配（承原仓 D9 多模块单体口径）。
 *
 * `scanBasePackages` 显式列出 Kortex 核心扫描根 `dev.yidafu.kortex`（装配根自身 + 各域模块的显式登记 bean）。
 * 本仓为 Kortex 核心侧，不引入 UWOC 业务层模块（`modules/uwoc-*` 上游扩展位）；若后续接入，
 * 扫描根与依赖登记只允许在装配根增量追加，核心域不感知业务层（依赖方向单向）。
 */
@SpringBootApplication(scanBasePackages = [KORTEX_SCAN_PACKAGE])
@ConfigurationPropertiesScan(basePackages = [KORTEX_SCAN_PACKAGE])
class Kortex2Application

/** Kortex 核心扫描根（与装配根同包，显式写出以便后续扩展位配对） */
private const val KORTEX_SCAN_PACKAGE = "dev.yidafu.kortex"

fun main(args: Array<String>) {
    // Spring runApplication 只有 vararg 通道，数组展开不可避免（detekt SpreadOperator 误报，承原仓同款注记）
    @Suppress("SpreadOperator")
    runApplication<Kortex2Application>(*args)
}
