package dev.yidafu.kortex.dispatch.infra

import dev.yidafu.kortex.dispatch.api.DispatcherTypeRegistryPort

/*
 * 分派器类型注册查询适配（R15-3 §7.4 校验臂②——「分派器类型未注册/停用」判定源）：
 * DispatchRegistrar（Spring 注入注册表 + 启停过滤）→ DispatcherTypeRegistryPort 归一形集合。
 * 域侧实现不挂 @Component——app 装配层经 DispatchCompileWiring 桥供给（端口类型唯一 bean）。
 */
class DispatcherTypeRegistryAdapter(
    private val registrar: DispatchRegistrar,
) : DispatcherTypeRegistryPort {
    /** 注册且启用中的 typeKey 归一形集合（小写连字符——normalizeDispatcher 同语义） */
    override fun registered(): Set<String> =
        registrar
            .all()
            .filter { registrar.isEnabled(it.typeKey) }
            .map { DispatchRegistrar.normalizeKey(it.typeKey) }
            .toSet()
}
