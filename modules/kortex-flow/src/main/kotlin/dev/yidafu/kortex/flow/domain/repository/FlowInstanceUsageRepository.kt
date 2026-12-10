package dev.yidafu.kortex.flow.domain.repository

import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.domain.table.FlowExecutionTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.jdbc.selectAll

/*
 * 实例使用面读仓（读面直读不过命令——「定义被用得怎样」的唯一读出口）。
 *
 * 实例头 = kx_flow_execution 的根执行行（parent_execution_id IS NULL，business_key 唯一索引），
 * def_key 只随根行落值；因此「某定义的在途实例」= 该 def_key 的根行里未落终值的那些。
 * 终值词表不在此另立清单：按 `ExecutionState.isFinal` 取反过滤，与内核行对象的终值判定同源——
 * 将来新增终值只改那一处，本谓词随之生效（反过来「枚举活跃态」的写法会把新增状态静默算成不在途）。
 */
class FlowInstanceUsageRepository {
    /** 该定义是否存在在途（未落终值）实例——发布响应「新版本不影响在途实例」这句话的事实依据 */
    fun existsActiveInstanceOfDef(defKey: String): Boolean =
        FlowExecutionTable
            .selectAll()
            .where {
                (FlowExecutionTable.defKey eq defKey) and
                    FlowExecutionTable.parentExecutionId.isNull() and
                    (FlowExecutionTable.state notInList FINAL_STATE_NAMES)
            }.limit(1)
            .any()

    private companion object {
        val FINAL_STATE_NAMES: List<String> = ExecutionState.entries.filter { it.isFinal }.map { it.name }
    }
}
