package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.runtime.api.FormDataReadContext
import dev.yidafu.kortex.runtime.api.FormDataReadHandler
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.OrgMembershipPort
import dev.yidafu.kortex.runtime.formdata.core.RuntimeErrorCodes
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderTransitionRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.FormDataVersionRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTransitionRow
import dev.yidafu.kortex.runtime.formdata.infra.gateway.DocumentTreeAssembler
import dev.yidafu.kortex.runtime.formdata.infra.gateway.DynamicTableGateway
import dev.yidafu.kortex.runtime.formdata.infra.gateway.TableGroupSchemaLoader
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.or
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 详情/列表/负载摘要读编排（§4.5 读路径 + §4.11.8 读义务）：详情读声明 dataReadKey 走读接管
 * （40959 未备案拒）；docVersion 参数 → 版本快照读不走接管（对齐原仓）；列表/负载实时读主表。
 */

@Service
@Suppress("LongParameterList") // 读编排聚合面：读链五件（仓/快照/schema/网关/SPI）+ 读接管 handler 收集
class DocumentQueryService(
    private val orderRepo: WorkOrderRepository,
    private val dataVersionRepo: FormDataVersionRepository,
    private val transitionRepo: WorkOrderTransitionRepository,
    private val snapshotApi: FormSnapshotApi,
    private val schemaLoader: TableGroupSchemaLoader,
    private val gateway: DynamicTableGateway,
    private val spi: SpiRegistry,
    @org.springframework.beans.factory.annotation.Autowired(required = false) private val readHandlers: List<FormDataReadHandler> =
        emptyList(),
) {
    init {
        readHandlers.forEach { handler -> spi.register(SpiTypeKeys.FORM_DATA_READ, FormDataReadHandler.spiKeyOf(handler.readKey), handler) }
    }

    /** 迁移时间线分页（读面核心设计 §2-4 端点表 40490——端点级单据存在性与详情防枚举同码；seq 升序仓序；web 读编排归位 core） */
    @Transactional(readOnly = true)
    fun transitionsOf(
        businessKey: String,
        page: Int,
        size: Int,
    ): Pair<List<WorkOrderTransitionRow>, Long> {
        orderRepo.requireByBusinessKey(businessKey) // 查无此行 40490（端点级——原仓 changelog 语义承接防枚举口径）
        return transitionRepo.pageByBusinessKey(businessKey, page, size)
    }

    /** 详情（主表投影 + 表单数据树；docVersion 非空 = 版本快照读不走接管） */
    @Transactional(readOnly = true)
    fun detail(
        businessKey: String,
        docVersion: Int?,
        actor: String,
    ): FormDataDocumentResult {
        val order = orderRepo.requireByBusinessKey(businessKey)
        val payload: JsonObject =
            if (docVersion != null) {
                dataVersionRepo.findByBusinessKeyAndVersion(businessKey, docVersion)?.payload as? JsonObject
                    ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "版本快照不存在：$businessKey@$docVersion")
            } else {
                readTreeOf(order, actor)
            }
        return FormDataDocumentResult(order, payload)
    }

    /** 版本链（WB2——docVersion 升序；未知单据返回空数组不 404） */
    @Transactional(readOnly = true)
    fun versions(businessKey: String): List<FormDataVersionRow> = dataVersionRepo.listByBusinessKey(businessKey)

    /** 版本快照详情（WB2——40490 双语义：单据缺/快照缺同码；非整数 version 42201） */
    @Transactional(readOnly = true)
    fun versionSnapshot(
        businessKey: String,
        versionRaw: String,
    ): FormDataDocumentResult {
        val version =
            versionRaw.toIntOrNull()
                ?: throw KortexException(
                    ErrorCodes.VALIDATION_FAILED,
                    "docVersion 非整数：$versionRaw",
                    listOf(
                        dev.yidafu.kortex.common.api
                            .FieldIssue("version", "整数字符串"),
                    ),
                )
        val order = orderRepo.requireByBusinessKey(businessKey)
        val row =
            dataVersionRepo.findByBusinessKeyAndVersion(businessKey, version)
                ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "版本快照不存在：$businessKey@$version")
        return FormDataDocumentResult(order, row.payload as? JsonObject ?: JsonObject(emptyMap()))
    }

    /**
     * 表单数据树读（E3 路由——声明 dataReadKey → handler 透传，40959 未备案/异常原样透出不回落；
     * 未声明 → readTree BFS 默认组装）。WB2 详情聚合复用入口（调用方持 readOnly 事务——单事务装配）。
     */
    fun readTreeOf(
        order: WorkOrderRow,
        actor: String,
    ): JsonObject {
        val snapshot = snapshotApi.snapshotOf(order.businessKey)
        val readKey = snapshot.publishConfig.dataReadKey
        if (readKey != null) {
            val registration =
                spi.lookup<FormDataReadHandler>(SpiTypeKeys.FORM_DATA_READ, FormDataReadHandler.spiKeyOf(readKey))
                    ?: throw KortexException(RuntimeErrorCodes.READ_KEY_UNKNOWN, "读接管键未备案：$readKey")
            return registration.implementation.read(
                FormDataReadContext(
                    businessKey = order.businessKey,
                    orderRow = order.toOrderSnapshot(),
                    actor =
                        dev.yidafu.kortex.runtime.api
                            .ActorInfo(actor),
                    documentSource =
                        dev.yidafu.kortex.runtime.api.DocumentSource(
                            snapshot.formKey,
                            snapshot.woTypeCode,
                            snapshot.bizPrefix,
                        ),
                    data = ReadPortAdapter(schemaLoader.load(snapshot), gateway, order.businessKey),
                ),
            )
        }
        return DocumentTreeAssembler.assemble(schemaLoader.load(snapshot), gateway, order.businessKey)
    }

    /** 详情结果（web 层投影源） */
    data class FormDataDocumentResult(
        val order: WorkOrderRow,
        val payload: JsonObject,
    )

    /** 只读 Port 适配（读接管 handler 的 readTree/queryRows 白名单宿主） */
    private class ReadPortAdapter(
        private val schema: dev.yidafu.kortex.runtime.formdata.infra.gateway.TableGroupSchema,
        private val gateway: DynamicTableGateway,
        private val businessKey: String,
    ) : dev.yidafu.kortex.runtime.api.BusinessDataReadPort {
        override fun readTree(businessKey: String): JsonObject = DocumentTreeAssembler.assemble(schema, gateway, this.businessKey)

        override fun queryRows(
            table: String,
            conditions: List<dev.yidafu.kortex.runtime.api.PortRowCondition>,
            sorts: List<dev.yidafu.kortex.runtime.api.PortRowSort>,
            limit: Int,
        ): List<dev.yidafu.kortex.runtime.api.PortRow> =
            gateway
                .queryRows(
                    schema = schema.requireMember(table),
                    businessKey = businessKey,
                    conditions = conditions.map { Triple(it.column, it.op.name, it.values) },
                    sorts = sorts.map { it.column to it.descending },
                    limit = limit.coerceIn(1, dev.yidafu.kortex.runtime.api.BusinessDataWritePort.MAX_QUERY_LIMIT),
                ).map { (id, cells) ->
                    dev.yidafu.kortex.runtime.api
                        .PortRow(id, cells)
                }
    }

    private fun WorkOrderRow.toOrderSnapshot() =
        dev.yidafu.kortex.runtime.api.OrderRowSnapshot(
            id = id,
            businessKey = businessKey,
            formKey = formKey,
            formVersion = formVersion,
            woTypeCode = woTypeCode,
            woTypeSubCode = woTypeSubCode,
            deptCode = deptCode,
            deptName = deptName,
            status = status,
            title = title,
            startedBy = startedBy,
            startedByName = startedByName,
            priority = priority,
            docVersion = docVersion,
            versionNo = versionNo,
            longitude = longitude?.toDouble(),
            latitude = latitude?.toDouble(),
            coordSystem = coordSystem,
            handlerActor = handlerActor,
            poolKey = poolKey,
        )
}

/** 可见域服务（§4.11.8——三类主体可见域谓词单点；查询层下推禁后过滤） */
@Service
class WorkOrderVisibilityService(
    private val orderRepo: WorkOrderRepository,
    private val orgPort: OrgMembershipPort,
) {
    /**
     * scope 可见域解析（WB1——可见域谓词单点：MINE = 申请人 ∪ 处理人 / POOL = 池成员 / DEPT = 主管子树；
     * DEPT 非主管 40302 / 词表非法 42201——§2-11-①「scope 角色闸先行，终止不装配」）。
     */
    @Transactional(readOnly = true)
    fun resolveScope(
        scope: String,
        actor: String,
    ): org.jetbrains.exposed.v1.core.Op<Boolean> =
        when (scope) {
            "MINE" -> {
                val t = dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable
                (t.startedBy eq actor) or (t.handlerActor eq actor)
            }

            "POOL" -> {
                val t = dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable
                val pools = orgPort.poolsOf(actor)
                if (pools.isEmpty()) t.poolKey eq "" else t.poolKey inList pools
            }

            "DEPT" -> {
                val t = dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable
                val subtree = orgPort.deptSubtreeOf(actor)
                if (subtree.isEmpty()) {
                    throw KortexException(ErrorCodes.FORBIDDEN, "DEPT 可见域仅主管角色（无部门子树权限）")
                }
                t.deptCode inList subtree
            }

            else -> throw KortexException(ErrorCodes.VALIDATION_FAILED, "未知 scope：$scope（MINE|POOL|DEPT）")
        }

    @Suppress("LongParameterList") // 列表查询参数族 = runtime.yaml listFormData 线参数一一对应
    @Transactional(readOnly = true)
    fun pageByScope(
        scope: String,
        actor: String,
        handlerActor: String?,
        poolKey: String?,
        page: Int,
        size: Int,
    ): Pair<List<WorkOrderRow>, Long> {
        val base = resolveScope(scope, actor)
        val t = dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable
        val withHandler = if (handlerActor == null) base else base and (t.handlerActor eq handlerActor)
        val predicate = if (poolKey == null) withHandler else withHandler and (t.poolKey eq poolKey)
        return orderRepo.pageByPredicate(predicate, page.coerceAtLeast(1), size.coerceIn(1, 200))
    }

    /** 负载摘要（实时读主表聚合——§4.11.8；不落日聚合） */
    @Transactional(readOnly = true)
    fun loadSummary(
        groupBy: String,
        deptCode: String?,
    ): List<LoadSummaryEntry> {
        val column =
            when (groupBy) {
                "HANDLER" -> dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.handlerActor
                "POOL" -> dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable.poolKey
                else -> throw KortexException(ErrorCodes.VALIDATION_FAILED, "未知 groupBy：$groupBy（HANDLER|POOL）")
            }
        val now = OffsetDateTime.now()
        return orderRepo
            .loadSummaryRows(column, deptCode)
            .groupBy { it.first }
            .map { (key, rows) ->
                LoadSummaryEntry(
                    key = key.orEmpty(),
                    name = key.orEmpty(),
                    openCount = rows.size.toLong(),
                    overdueCount = rows.count { it.second.deadlineAt?.isBefore(now) == true }.toLong(),
                    avgAgeMinutes =
                        rows
                            .map {
                                java.time.Duration
                                    .between(it.second.startedAt, now)
                                    .seconds / 60.0
                            }.average(),
                    oldestAt = rows.minOf { it.second.startedAt }.toString(),
                )
            }.sortedBy { it.key }
    }

    data class LoadSummaryEntry(
        val key: String,
        val name: String,
        val openCount: Long,
        val overdueCount: Long,
        val avgAgeMinutes: Double,
        val oldestAt: String,
    )
}
