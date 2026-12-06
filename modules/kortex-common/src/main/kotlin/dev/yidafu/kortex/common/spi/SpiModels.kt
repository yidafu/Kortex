package dev.yidafu.kortex.common.spi

/**
 * SPI 契约版本标注（语义照搬原仓 platform/spi，M11 §6.1）：主版本不兼容、次版本向后兼容；
 * 注册时兼容检查 = 实现接口 @Since ≤ 平台当前契约版本。
 */
@MustBeDocumented
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class Since(
    val version: String,
)

/** SPI 注册条目来源（语义照搬原仓 M11 §6.1）：core 内置 / plugin 插件（插件生态引入后启用热启停守卫） */
sealed interface SpiSource {
    data object Core : SpiSource

    data class Plugin(
        val id: String,
        val version: String,
    ) : SpiSource

    /** 能力清单展示用来源标签：core | plugin:<id>:<version> */
    fun label(): String =
        when (this) {
            Core -> "core"
            is Plugin -> "plugin:$id:$version"
        }
}

/**
 * SPI 注册条目（语义照搬原仓 M11 §6.1 SpiRegistration）：按 typeKey+key 路由；
 * implementation 为经 Spring 容器承载的 bean 实例（保留依赖注入）。
 */
data class SpiRegistration<T : Any>(
    val typeKey: String,
    val key: String,
    val implementation: T,
    val source: SpiSource,
    val since: String,
)

/**
 * SPI 实现自描述（ServiceLoader 发现通道的键元数据来源）：实现类除实现 SPI 接口外实现本接口，
 * 注册表据此入表路由。Kortex2 主注册通道 = Spring bean 收集（List<接口> 构造注入），本接口为
 * ServiceLoader 备用通道预留（插件生态批启用）。
 */
interface SpiDescriptor {
    val spiTypeKey: String
    val spiKey: String
}

/** 内置 SPI 扩展点 typeKey 清单（随域落码续编；命名对齐原仓 SpiTypeKeys） */
object SpiTypeKeys {
    /** 表单数据写接管（表单域 §4.3-20 载体 A FormDataWriteHandler） */
    const val FORM_DATA_WRITE = "form-data-write"

    /** 表单数据读接管（表单域 §4.3-20 FormDataReadHandler） */
    const val FORM_DATA_READ = "form-data-read"

    /** E17 QuickJS 宿主函数库贡献方（表单域 §4.13.2 R12-b，2026-11-12 A3 批落缝） */
    const val SCRIPT_FUNCTION_CONTRIBUTOR = "script-function-contributor"

    /** E8 节点视图解析槽位（表单域 §4.13.1 R12-a——P6.3 落码启用，先占词表位） */
    const val PERMISSION_SET_PROVIDER = "permission-set-provider"

    /** T1 服务任务 SPI 载体（流程引擎核心设计 §2.3 serviceTask 卡——ServiceTaskInvoker，V3 键备案校验同源） */
    const val SERVICE_TASK = "service-task"
}
