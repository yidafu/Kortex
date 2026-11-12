package dev.yidafu.kortex.dispatch.api

/*
 * 分派契约侧操作人快照（编排方临时修复：kortex-api 零项目依赖裁定下，跨域契约入参的操作人
 * 载体须落 api 本包——与 common.actor.ActorSnapshot 字段同构；dispatch 域模块内自行映射互转，
 * 不引 common 类型进 api。落位终裁（合并为一处/上收 common）随分派域批收口回填）。
 */
data class ActorSnapshot(
    val username: String,
    val personId: String? = null,
    val name: String? = null,
    val tenantId: String = DEFAULT_TENANT_ID,
) {
    companion object {
        const val DEFAULT_TENANT_ID = "DEFAULT"
    }
}
