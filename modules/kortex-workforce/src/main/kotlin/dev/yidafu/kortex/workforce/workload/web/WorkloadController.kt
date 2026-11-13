package dev.yidafu.kortex.workforce.workload.web

import dev.yidafu.kortex.workforce.api.model.WorkloadList
import dev.yidafu.kortex.workforce.api.rest.WorkloadsApi
import dev.yidafu.kortex.workforce.workload.core.WorkloadReadService
import dev.yidafu.kortex.workforce.workload.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /workloads 1 path 1 op 控制器（§2.5.1 #36）：C3 W3 面接线——批量快照读
 * （无快照者不出现于结果——不落假 0，D31 降级口径读面承载）。
 * 投影就近 mapper 同包收口（设计 §2.4.5 workload/web 行口径——协议映射零业务语义）。
 */
@RestController
class WorkloadController(
    private val readService: WorkloadReadService,
) : WorkloadsApi {
    override fun listWorkloadSnapshots(personIds: List<Long>): ResponseEntity<WorkloadList> =
        ResponseEntity.ok(WorkloadList(workloads = readService.snapshots(personIds).values.map { it.toWire() }))
}
