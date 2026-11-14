package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.runtime.api.FormDataWriteHandler
import org.springframework.stereotype.Component

/*
 * #14 接管键备案校验（表单域核心设计 §4.5 ①欠账——发布期接管键备案闸；C9 落码）：
 * 发布配置声明（publish_config 列）dataWriteKey / dataReadKey 引用的接管键必须在 SpiRegistry
 * 对应扩展点（form-data-write / form-data-read）备案（运行期 lookup 未备案 40956/40959 的发布期
 * 前置闸——声明即失效不如发布即拦截）；未备案 = ERROR。键归一复用 FormDataWriteHandler.spiKeyOf
 * 三处共用纪律（注册/发布校验/运行期解析）。slaKey/escalationKey 策略资产存在性校验跨域（SLA 域
 * 资产注册表），不在本检查；无接管键（声明全空默认通道）= 跳过。
 */

@Component
class Check14TakeoverKeys(
    private val spiRegistry: SpiRegistry,
) : FormPublishCheck {
    override val order: Int = 14

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        val config = ctx.def.publishConfig
        return buildList {
            config.dataWriteKey?.let { key ->
                declaredKeyIssue(key, SpiTypeKeys.FORM_DATA_WRITE, "写接管", ::writeRegistered)?.let { add(it) }
            }
            config.dataReadKey?.let { key ->
                declaredKeyIssue(key, SpiTypeKeys.FORM_DATA_READ, "读接管", ::readRegistered)?.let { add(it) }
            }
        }
    }

    /** 声明键备案判定（归一后 lookup 未命中 = 未备案 ERROR；命中即通过） */
    private fun declaredKeyIssue(
        declaredKey: String,
        typeKey: String,
        label: String,
        registered: (String) -> Boolean,
    ): PublishIssueValue? {
        val normalized = FormDataWriteHandler.spiKeyOf(declaredKey)
        if (registered(normalized)) return null
        return PublishIssueValue.error(
            CHECK_ID,
            "${label}键未备案：$declaredKey（注册键 $normalized @ $typeKey 不在 SpiRegistry——发布期备案闸，§4.5）",
        )
    }

    private fun writeRegistered(normalizedKey: String): Boolean =
        spiRegistry.lookup<Any>(SpiTypeKeys.FORM_DATA_WRITE, normalizedKey) != null

    private fun readRegistered(normalizedKey: String): Boolean = spiRegistry.lookup<Any>(SpiTypeKeys.FORM_DATA_READ, normalizedKey) != null

    companion object {
        const val CHECK_ID = "14"
    }
}
