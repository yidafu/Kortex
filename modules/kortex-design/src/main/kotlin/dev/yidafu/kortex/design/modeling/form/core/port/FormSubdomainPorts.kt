package dev.yidafu.kortex.design.modeling.form.core.port

import dev.yidafu.kortex.design.modeling.table.core.TableRegistryService
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.wotype.core.WoTypeQueryService
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/*
 * form 子域端口族（表单域 §2.7.1 端口表；A2 落两条——#6 DictQueryPort 随 C1、ScriptEvaluator 随 A3）：
 * 接口在 form 侧声明、适配器同包落位委托同模块兄弟子域（form→table / form→wotype 正向直连，
 * §4.10.2/§5.1 方向收口表；跨模块化时以接口为替换缝）。
 */

/** 注册中心读面（发布校验 #11/#12 + 快照表结构版本集 + 绑定可选表清单共用；R15-1 增 ACTIVE 计数） */
interface TableRegistryReadPort {
    fun entriesOf(tableNames: Collection<String>): List<TableRegistryRow>

    /** ACTIVE 表计数（R15-1 readiness 步①判据——「至少 1 张 ACTIVE 表可组表组」） */
    fun countActiveTables(): Int
}

@Component
class TableRegistryReadAdapter(
    private val service: TableRegistryService,
) : TableRegistryReadPort {
    @Transactional(readOnly = true)
    override fun entriesOf(tableNames: Collection<String>): List<TableRegistryRow> = service.entriesOf(tableNames)

    @Transactional(readOnly = true)
    override fun countActiveTables(): Int = service.listActiveTables().size
}

/** wotype 查询面（发布校验 #3/#4、changeBinding 候选校验、bizPrefix 解析） */
interface WoTypeQueryPort {
    fun get(typeCode: String): WoTypeRow?

    fun isLaunchable(typeCode: String): Boolean

    /** 节点及祖先启用（发布校验 #4；prefix 独立于 #3） */
    fun ancestryEnabled(typeCode: String): Boolean
}

@Component
class WoTypeQueryAdapter(
    private val service: WoTypeQueryService,
) : WoTypeQueryPort {
    override fun get(typeCode: String): WoTypeRow? = service.get(typeCode)

    override fun isLaunchable(typeCode: String): Boolean = service.isLaunchable(typeCode)

    override fun ancestryEnabled(typeCode: String): Boolean = service.ancestryEnabled(typeCode)
}
