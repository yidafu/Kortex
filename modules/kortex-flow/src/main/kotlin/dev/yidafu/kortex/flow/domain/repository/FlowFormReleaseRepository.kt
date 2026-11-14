package dev.yidafu.kortex.flow.domain.repository

import dev.yidafu.kortex.flow.domain.table.FlowFormReleaseTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import org.springframework.stereotype.Component

/*
 * 流程表单 R15 读仓（kx_flow_form_release / kx_node_binding——R15-1 批只读投影面）。
 * 写面（联合发布 INSERT / 绑定 upsert）随 R15-4/R15-3 批落位。仓不发起新事务，事务边界在
 * core 服务层 / 调用方（平台定式）；INSERT-only 台账零逻辑删位（§9.1 不可变）。
 */

@Component
class FlowFormReleaseRepository {
    /** 最新发布版本号（INSERT-only 台账 latest = max(release_version)——§8.3；无发布 = null） */
    fun latestReleaseVersion(formKey: String): Int? =
        FlowFormReleaseTable
            .select(FlowFormReleaseTable.releaseVersion)
            .where { FlowFormReleaseTable.formKey eq formKey }
            .maxOfOrNull { it[FlowFormReleaseTable.releaseVersion] }
}
