package dev.yidafu.kortex.dispatch.infra

import dev.yidafu.kortex.dispatch.api.AtomicDispatcher
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatcherStateRepository
import org.springframework.stereotype.Component

/*
 * Spring 注入注册表（§2.5）：List<AtomicDispatcher> → typeKey 归一映射（小写连字符）；
 * 停用过滤 = DispatcherState 停用行集（无行 = 启用，D25 缺省语义）。装配期构建运行期只读
 * （ServiceLoader 插件通道随生态引入 §6-8——接口签名不变零改管道）。
 */

@Component
class DispatchRegistrar(
    dispatchers: List<AtomicDispatcher>,
    private val dispatcherStateRepository: DispatcherStateRepository,
    private val transactions: DispatchTransactions,
) {
    /** 注册表快照（装配期构建；停用过滤在 refresh——启停端点变更后失效重读） */
    private val registry: Map<String, AtomicDispatcher> =
        dispatchers.associateBy { dispatcher -> normalizeKey(dispatcher.typeKey) }

    @Volatile
    private var disabledKeys: Set<String>? = null

    /** 停用键集重读（DispatcherStateService 变更后调用；无事务自开只读短事务） */
    fun refresh() {
        disabledKeys =
            transactions.readOnly {
                dispatcherStateRepository.disabledTypeKeys().map(::normalizeKey).toSet()
            }
    }

    /** 惰性首读（建表先于装配期查询——SchemaBoot/迁移 runner 时序解耦） */
    private fun disabled(): Set<String> {
        disabledKeys?.let { return it }
        synchronized(this) {
            if (disabledKeys == null) refresh()
            return disabledKeys.orEmpty()
        }
    }

    /** 注册表查询（未注册或停用 → null——管道空集留痕，40435 仅发布校验/启停端点） */
    fun lookup(typeKey: String): AtomicDispatcher? = registry[normalizeKey(typeKey)]?.takeIf { normalizeKey(it.typeKey) !in disabled() }

    /** 全量注册（含停用条目——能力清单 enabled 叠加消费，§2.3.5） */
    fun all(): Collection<AtomicDispatcher> = registry.values

    fun isEnabled(typeKey: String): Boolean = normalizeKey(typeKey) !in disabled()

    companion object {
        /** typeKey 归一（小写连字符归一形——snake/大小写变体统一） */
        fun normalizeKey(raw: String): String = raw.trim().lowercase().replace('_', '-')
    }
}
