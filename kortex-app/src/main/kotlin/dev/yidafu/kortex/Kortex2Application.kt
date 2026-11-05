package dev.yidafu.kortex

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

/** 装配入口：全平台唯一可执行产物；域实现经模块汇入，app 只做装配（承原仓 D9 多模块单体口径） */
@SpringBootApplication
@ConfigurationPropertiesScan
class Kortex2Application

fun main(args: Array<String>) {
    // Spring runApplication 只有 vararg 通道，数组展开不可避免（detekt SpreadOperator 误报，承原仓同款注记）
    @Suppress("SpreadOperator")
    runApplication<Kortex2Application>(*args)
}
