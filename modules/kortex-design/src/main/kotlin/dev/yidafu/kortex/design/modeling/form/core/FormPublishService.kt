package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.form.core.event.FormDomainEvent
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeBindingService
import dev.yidafu.kortex.design.modeling.form.core.flowform.NodeDispatchService
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadPort
import dev.yidafu.kortex.design.modeling.form.core.port.WoTypeQueryPort
import dev.yidafu.kortex.design.modeling.form.core.publish.FormPublishCheck
import dev.yidafu.kortex.design.modeling.form.core.publish.PublishContext
import dev.yidafu.kortex.design.modeling.form.core.publish.PublishIssueValue
import dev.yidafu.kortex.design.modeling.form.core.snapshot.BindingEntry
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotTableGroupEntry
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.core.state.FormEvent
import dev.yidafu.kortex.design.modeling.form.core.state.FormStateMachine
import dev.yidafu.kortex.design.modeling.form.core.widget.WidgetRegistryService
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormTableGroupRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.PublishConfigView
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Objects
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 发布编排器（表单域 §2.7.3 伪代码级落码；校验管线对草稿现态只读、先于事务性写段）：
 * 单发布事务 = 快照行 + def CAS + outbox 入箱 + 审计同事务（失败整体回滚、无版本号占用）；
 * 规范写序 = 版本行先插 → def 行 CAS 后置（CAS 失配 = 40922）；
 * 幂等防呆 = 已发布无草稿变更再发布拒绝（FORM_STATUS_INVALID）。
 */

@Service
@Suppress("LongParameterList") // 依赖直注（§2.3：参数打包躲 detekt 已废止；扇入过大即拆服务——发布编排 = 全协作者汇聚点）
class FormPublishService(
    private val defRepo: FormDefRepository,
    private val fieldRepo: FormFieldRepository,
    private val layoutRepo: FormLayoutRepository,
    private val versionRepo: FormVersionRepository,
    private val groupRepo: FormTableGroupRepository,
    private val bindingService: FieldBindingService,
    private val tableRegistry: TableRegistryReadPort,
    private val woTypePort: WoTypeQueryPort,
    private val widgetRegistry: WidgetRegistryService,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
    private val nodeBindings: NodeBindingService,
    private val nodeDispatchers: NodeDispatchService,
    checks: List<FormPublishCheck>,
) {
    private val orderedChecks: List<FormPublishCheck> = checks.sortedBy { it.order }

    data class PublishResultValue(
        val published: Boolean,
        val version: Int?,
        val issues: List<PublishIssueValue>,
    )

    /**
     * 发布（切片 D 增声明参数：publishConfig 非空 = 发布时声明锁定——先落 kx_form_def.publish_config
     * 再跑校验链，Check14/Check15 读到的即本次声明值；缺省 null = 沿用库现值，零破坏）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun publish(
        formKey: String,
        publishConfig: PublishConfigView? = null,
    ): PublishResultValue {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        FormStateMachine.assertCan(def.status, FormEvent.PUBLISH) { hasDraftChanges(def) }
        val effectiveDef =
            if (publishConfig == null) {
                def
            } else {
                defRepo.updatePublishConfig(
                    def.id,
                    publishConfig,
                    ActorContext.require().username,
                    OffsetDateTime.now(ZoneOffset.UTC),
                )
                // 同事务行不消失（L77 已校验在场）——Java 内在非空断言，零 kover 合成分支（L131 同款）
                Objects.requireNonNull<FormDefRow>(defRepo.findByKey(formKey))
            }

        val rows = fieldRepo.listByFormKey(formKey, includeDeprecated = false)
        val bindings = bindingService.getBindings(formKey)
        val tableGroup = groupRepo.listByFormKey(formKey)
        val tableEntries = tableEntriesOf(bindings, tableGroup)
        val woType = def.woTypeCode?.let { woTypePort.get(it) } // 缺失 → null → #4 报节点不存在
        val launchable = def.woTypeCode?.let { woTypePort.ancestryEnabled(it) } ?: false // #4 语义：节点及祖先启用（prefix 属 #3）
        val previousFields = previousFieldsOf(def)
        val layoutTree = layoutRepo.findByKey(formKey)?.layoutTree
        val blocks = LayoutBlocks.parse(layoutTree) // #13 块归属 + 快照 blocks 成员同源（R13）
        // R15-3 节点扩展草稿集（#18/#19 消费——两服务读通道内部未绑流程 = 空集，独立表单零回归）
        val nodeBindingViews = nodeBindings.list(formKey)
        val nodeDispatchSpecs = nodeDispatchers.list(formKey)
        val userTaskKeys = nodeBindings.userTaskRefs(formKey).map { it.nodeKey }

        val issues =
            orderedChecks.flatMap {
                it.check(
                    PublishContext(
                        def = effectiveDef,
                        rows = rows,
                        bindings = bindings,
                        tableEntries = tableEntries,
                        woType = woType,
                        woTypeLaunchable = launchable,
                        enabledWidget = { key -> widgetRegistry.findEnabled(key) },
                        previousFields = previousFields,
                        blocks = blocks,
                        tableGroup = tableGroup,
                        userTasks = userTaskKeys,
                        nodeBindings = nodeBindingViews,
                        nodeDispatchSpecs = nodeDispatchSpecs,
                    ),
                )
            }
        if (issues.isNotEmpty()) return PublishResultValue(false, null, issues)

        val nextVersion = def.currentVersion + 1
        val previousKeys = previousFields?.map { it.fieldKey }?.toSet()
        val deprecatedKeys = SnapshotAssembler.deprecatedKeysOf(previousKeys, rows)
        val dictKeys = SnapshotAssembler.dictKeysOf(rows)
        val tableVersions = tableEntries.associate { it.tableName to it.currentStructureVersion }
        val snapshot =
            SnapshotAssembler.assemble(
                def,
                rows,
                layoutTree,
                nextVersion,
                Objects.requireNonNull<WoTypeRow>(woType, "校验链通过即绑定节点就绪（#3/#4 已拦）").prefix,
                bindings.map { BindingEntry(it.fieldKey, it.tableName, it.columnName) },
                tableVersions,
                blocks,
                tableGroupSnapshotOf(tableGroup, tableEntries),
            )
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)

        // 规范写序：版本行先插（发布后不可变）→ def 行 CAS 后置
        versionRepo.insert(
            formKey,
            nextVersion,
            SnapshotAssembler.serialize(snapshot, dictKeys, deprecatedKeys),
            dictKeys,
            deprecatedKeys,
            actor,
            now,
        )
        requireCas(
            defRepo.casPublish(def.id, def.versionNo, nextVersion, actor, now),
            FormErrorCodes.FORM_VERSION_CONFLICT,
            "表单已被并发修改，请刷新后重试（version=${def.versionNo}）",
        )
        outbox.publish(
            FormDomainEvent.FormPublished(formKey, nextVersion, def.woTypeCode, snapshot.bizPrefix, actor).toKEvent(),
        )
        audit.record(
            AuditEntry(
                "FORM_PUBLISH",
                formKey,
                actor,
                buildJsonObject {
                    put("version", nextVersion)
                    put("fieldCount", rows.size)
                },
            ),
        )
        return PublishResultValue(true, nextVersion, emptyList())
    }

    @Transactional
    fun disable(formKey: String) {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        FormStateMachine.assertCan(def.status, FormEvent.DISABLE)
        transitionStatus(formKey, def, FormStatus.DISABLED, "FORM_DISABLE")
    }

    @Transactional
    fun enable(formKey: String) {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        FormStateMachine.assertCan(def.status, FormEvent.ENABLE)
        transitionStatus(formKey, def, FormStatus.PUBLISHED, "FORM_ENABLE")
    }

    /** 启停状态迁移（CAS 兜底并发；变更族 afterCommit 尽力而为事件随消息域 KEventBus 批——未装配不发射） */
    private fun transitionStatus(
        formKey: String,
        def: FormDefRow,
        target: FormStatus,
        action: String,
    ) {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        requireCas(
            defRepo.updateStatus(def.id, def.versionNo, target, actor, now),
            FormErrorCodes.FORM_VERSION_CONFLICT,
            "表单已被并发修改，请刷新后重试（version=${def.versionNo}）",
        )
        audit.record(AuditEntry(action, formKey, actor, buildJsonObject { put("to", target.name) }))
    }

    /** 已发布无草稿变更 = 字段行规范化指纹（含 ext_json）排序多重集比较（U3 口径；快照缺失/解析失败保守放行） */
    private fun hasDraftChanges(def: FormDefRow): Boolean {
        val previous = previousFieldsOf(def) ?: return true
        val previousFingerprints = previous.map { FieldKeySpecs.fingerprintOf(it) }.sortedBy { it.fieldKey }
        val currentFingerprints =
            fieldRepo
                .listByFormKey(def.formKey, includeDeprecated = false)
                .map { FieldKeySpecs.fingerprintOf(it) }
                .sortedBy { it.fieldKey }
        return previousFingerprints != currentFingerprints
    }

    /** 上版快照扁平字段集（行缺失/解析失败降级 null——防呆放行发布，§2.7.4② 原仓口径） */
    private fun previousFieldsOf(def: FormDefRow): List<SnapshotField>? {
        if (def.currentVersion == 0) return null // guard 路径仅 PUBLISHED 可达（v≥1）——防御位
        val row = versionRepo.findByVersion(def.formKey, def.currentVersion) ?: return null
        return try {
            SnapshotAssembler.fieldsOf(SnapshotAssembler.parse(row.snapshot))
        } catch (ignored: Exception) {
            null
        }
    }

    /**
     * 结构版本集来源表（R15-2）：
     * 表组在场 = 流程表单优先表组取（MANAGED/ASSOC 无绑定行也进版本集——§3.4）；无表组走旧口径
     * （绑定反查——独立表单零回归）。
     */
    private fun tableEntriesOf(
        bindings: List<FieldBindingRow>,
        tableGroup: List<FormTableGroupRow>,
    ): List<TableRegistryRow> =
        tableRegistry.entriesOf(
            if (tableGroup.isNotEmpty()) tableGroup.map { it.tableName }.distinct() else bindings.map { it.tableName }.distinct(),
        )

    /** 表组快照投影（结构版本随发布时注册中心现状冻结——§3.4；#16 悬空闸上游已拦，getValue fail-fast） */
    private fun tableGroupSnapshotOf(
        tableGroup: List<FormTableGroupRow>,
        tableEntries: List<TableRegistryRow>,
    ): List<SnapshotTableGroupEntry> {
        val versionByName = tableEntries.associateBy { it.tableName }
        return tableGroup.map {
            SnapshotTableGroupEntry(
                tableName = it.tableName,
                role = it.role.name,
                parentTableName = it.parentTableName,
                joinColumn = it.joinColumn,
                displayName = it.displayName,
                sortNo = it.sortNo,
                structureVersion = versionByName.getValue(it.tableName).currentStructureVersion,
            )
        }
    }
}
