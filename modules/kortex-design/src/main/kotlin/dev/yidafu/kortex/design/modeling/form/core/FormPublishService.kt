package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.json.KJson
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
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FieldNode
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FormSnapshot
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotPayload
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
import dev.yidafu.kortex.design.modeling.form.domain.table.FormLayoutRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.PublishConfigView
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Objects
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 发布编排器（表单域伪代码级落码；校验管线对草稿现态只读、先于事务性写段）：
 * 单发布事务 = 快照行 + def CAS + outbox 入箱 + 审计同事务（失败整体回滚、无版本号占用）；
 * 规范写序 = 版本行先插 → def 行 CAS 后置（CAS 失配 = 40922）；
 * 幂等防呆 = 已发布无草稿变更再发布拒绝（FORM_STATUS_INVALID）。
 */

@Service
@Suppress("LongParameterList") // 依赖直注（参数打包躲 detekt 已废止；扇入过大即拆服务——发布编排 = 全协作者汇聚点）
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
     * 发布配置先作为候选值校验，缺省沿用定义头。校验通过后随版本快照冻结，并与定义头 CAS 同事务写入。
     * R15-4 WARN 放行修正（ERROR 一票否决 / WARN 放行进结果，不再误拦）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun publish(
        formKey: String,
        publishConfig: PublishConfigView? = null,
    ): PublishResultValue {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        val effectiveDef = def.copy(publishConfig = publishConfig ?: def.publishConfig)
        FormStateMachine.assertCan(def.status, FormEvent.PUBLISH) { hasDraftChanges(effectiveDef) }

        val issues = runChecks(effectiveDef)
        val blocking = issues.filter { it.level != PublishIssueValue.LEVEL_WARN }
        if (blocking.isNotEmpty()) return PublishResultValue(false, null, issues)

        val nextVersion = def.currentVersion + 1
        val previousKeys = previousFieldsOf(def)?.map { it.fieldKey }?.toSet()
        val deprecatedKeys = SnapshotAssembler.deprecatedKeysOf(previousKeys, rowsOf(effectiveDef))
        val dictKeys = dictKeysOf(effectiveDef)
        val tableVersions = tableVersionsOf(effectiveDef)
        val layoutTree = layoutOf(effectiveDef)
        // 叶子列绑定进 bindings（运行态消费面）；整表声明行单独进 declarations（草稿脏稿判定 + 交换回读）
        val currentBindings = bindingService.getBindings(effectiveDef.formKey)
        val bindingEntries = currentBindings.filterNot { it.isDeclaration }.map { BindingEntry(it.fieldKey, it.tableName, it.columnName) }
        val declarationEntries = currentBindings.filter { it.isDeclaration }.map { BindingEntry(it.fieldKey, it.tableName, it.columnName) }
        val snapshot =
            SnapshotAssembler.assemble(
                effectiveDef,
                rowsOf(effectiveDef),
                layoutTree,
                nextVersion,
                Objects.requireNonNull<WoTypeRow>(woTypeOf(effectiveDef), "校验链通过即绑定节点就绪（#3/#4 已拦）").prefix,
                bindingEntries,
                tableVersions,
                LayoutBlocks.parse(layoutTree),
                tableGroupSnapshotOf(effectiveDef),
                declarationEntries,
                LayoutBlocks.spansOf(layoutTree),
            )
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)

        // 规范写序：版本行先插（发布后不可变）→ def 行 CAS 后置
        versionRepo.insert(
            formKey,
            nextVersion,
            SnapshotAssembler.serialize(snapshot, dictKeys, deprecatedKeys, effectiveDef.publishConfig),
            dictKeys,
            deprecatedKeys,
            actor,
            now,
        )
        requireCas(
            defRepo.casPublish(def.id, def.versionNo, nextVersion, effectiveDef.publishConfig, actor, now),
            FormErrorCodes.FORM_VERSION_CONFLICT,
            "表单已被并发修改，请刷新后重试（version=${def.versionNo}）",
        )
        outbox.publish(
            FormDomainEvent.FormPublished(formKey, nextVersion, effectiveDef.woTypeCode, snapshot.bizPrefix, actor).toKEvent(),
        )
        audit.record(
            AuditEntry(
                "FORM_PUBLISH",
                formKey,
                actor,
                buildJsonObject {
                    put("version", nextVersion)
                    put("fieldCount", rowsOf(effectiveDef).size)
                },
            ),
        )
        return PublishResultValue(true, nextVersion, issues)
    }

    /** 校验链只读面（R15-4 ——发布前校验不落任何行；声明写面归 publish 专属前置）*/
    @Transactional(readOnly = true)
    fun validate(formKey: String): List<PublishIssueValue> {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        return runChecks(def)
    }

    /** 草稿脏稿判定公开面（R15-4 复用口径——FormReleasePort 无脏稿复用最新 form_version 判据）*/
    @Transactional(readOnly = true)
    fun hasDraftChanges(formKey: String): Boolean {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        return hasDraftChanges(def)
    }

    /** 校验链装配与执行（publish / validate 共用管线——ctx 供源单点，校验先于事务性写段）*/
    private fun runChecks(def: FormDefRow): List<PublishIssueValue> {
        val rows = fieldRepo.listByFormKey(def.formKey, includeDeprecated = false)
        val bindings = bindingService.getBindings(def.formKey)
        val tableGroup = groupRepo.listByFormKey(def.formKey)
        val tableEntries = tableEntriesOf(bindings, tableGroup)
        val woType = def.woTypeCode?.let { woTypePort.get(it) } // 缺失 → null → #4 报节点不存在
        val launchable = def.woTypeCode?.let { woTypePort.ancestryEnabled(it) } ?: false // #4 语义：节点及祖先启用（prefix 属 #3）
        val previousFields = previousFieldsOf(def)
        val layoutTree = layoutRepo.findByKey(def.formKey)?.layoutTree
        val blocks = LayoutBlocks.parse(layoutTree) // #13 块归属 + 快照 blocks 成员同源（R13）
        // R15-3 节点扩展草稿集（#18/#19 消费——两服务读通道内部未绑流程 = 空集，独立表单零回归）
        val processKey = def.publishConfig.approvalKey
        val nodeBindingViews = nodeBindings.listForProcess(processKey)
        val nodeDispatchSpecs = nodeDispatchers.listForProcess(processKey)
        val userTaskKeys = nodeBindings.userTaskRefsForProcess(processKey).map { it.nodeKey }

        return orderedChecks.flatMap {
            it.check(
                PublishContext(
                    def = def,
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
    }

    // ------------------------------------------------------------ ctx 供源（runChecks 与快照装配共用单点）

    private fun rowsOf(def: FormDefRow) = fieldRepo.listByFormKey(def.formKey, includeDeprecated = false)

    private fun dictKeysOf(def: FormDefRow) = SnapshotAssembler.dictKeysOf(rowsOf(def))

    /** 发布过闸即布局行在场（#13 块目录非空已拦）——JDK 内在断言零 kover 合成分支（L102 同款口径） */
    private fun layoutOf(def: FormDefRow) = Objects.requireNonNull<FormLayoutRow>(layoutRepo.findByKey(def.formKey)).layoutTree

    /** 发布过闸即 woTypeCode 已绑（#3/#4 已拦）——JDK 内在断言零 kover 合成分支（L102 同款口径） */
    private fun woTypeOf(def: FormDefRow) = woTypePort.get(Objects.requireNonNull<String>(def.woTypeCode))

    private fun tableVersionsOf(def: FormDefRow): Map<String, Int> {
        val bindings = bindingService.getBindings(def.formKey)
        val tableGroup = groupRepo.listByFormKey(def.formKey)
        return tableEntriesOf(bindings, tableGroup).associate { it.tableName to it.currentStructureVersion }
    }

    private fun tableGroupSnapshotOf(def: FormDefRow): List<SnapshotTableGroupEntry> {
        val tableGroup = groupRepo.listByFormKey(def.formKey)
        val tableEntries = tableEntriesOf(bindingService.getBindings(def.formKey), tableGroup)
        return tableGroupSnapshotOf(tableGroup, tableEntries)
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

    /**
     * 草稿脏稿判定（决定已发布表单能否再发布）：
     * 与上版快照比较 fields / layout（含块目录）/ 叶子绑定 / 整表声明行 / 表组 / woTypeCode / publishConfig；
     * 任一不同 = 有草稿变更。旧版快照缺配置或解析失败 = 放行（防呆，不把历史数据问题当「无变更」）。
     */
    private fun hasDraftChanges(def: FormDefRow): Boolean {
        val previous = previousPayloadOf(def) ?: return true
        if (previous.publishConfig != def.publishConfig) return true
        val snapshot = decodeSnapshot(previous) ?: return true
        return snapshotDiffers(snapshot, def)
    }

    /** 快照逐段比对（任一段不同 = 有草稿变更；|| 短路保持「先字段后布局」的既有语义） */
    private fun snapshotDiffers(
        snapshot: FormSnapshot,
        def: FormDefRow,
    ): Boolean =
        snapshot.woTypeCode != def.woTypeCode ||
            fieldFingerprintsOf(snapshot.fields) != currentFieldFingerprints(def) ||
            snapshot.layout != currentLayoutOf(def) ||
            bindingFingerprintOf(snapshot.bindings) != currentBindingFingerprint(def) ||
            declarationFingerprintOf(snapshot.declarations) != currentDeclarationFingerprint(def) ||
            tableGroupFingerprintOf(snapshot.tableGroup) != currentTableGroupFingerprint(def)

    /** 上版快照整体解码（失败 = 放行发布；字段/布局/声明段共用一次解码） */
    private fun decodeSnapshot(payload: SnapshotPayload): FormSnapshot? =
        runCatching { KJson.default.decodeFromJsonElement(FormSnapshot.serializer(), payload.json) }.getOrNull()

    private fun fieldFingerprintsOf(fields: List<SnapshotField>): List<FieldKeySpecs.FieldFingerprint> =
        FieldNode.flatten(fields).map { FieldKeySpecs.fingerprintOf(it) }.sortedBy { it.fieldKey }

    private fun currentFieldFingerprints(def: FormDefRow): List<FieldKeySpecs.FieldFingerprint> =
        fieldRepo
            .listByFormKey(def.formKey, includeDeprecated = false)
            .map { FieldKeySpecs.fingerprintOf(it) }
            .sortedBy { it.fieldKey }

    private fun currentLayoutOf(def: FormDefRow): JsonElement? = layoutRepo.findByKey(def.formKey)?.layoutTree

    private fun bindingFingerprintOf(bindings: List<BindingEntry>): Map<String, Pair<String, String>> =
        bindings.associate { it.fieldKey to (it.tableName to it.columnName) }

    private fun currentBindingFingerprint(def: FormDefRow): Map<String, Pair<String, String>> =
        bindingService
            .getBindings(def.formKey)
            .filterNot { it.isDeclaration }
            .associate { it.fieldKey to (it.tableName to it.columnName) }

    private fun declarationFingerprintOf(declarations: List<BindingEntry>): Map<String, Pair<String, String>> =
        declarations.associate { it.fieldKey to (it.tableName to it.columnName) }

    private fun currentDeclarationFingerprint(def: FormDefRow): Map<String, Pair<String, String>> =
        bindingService
            .getBindings(def.formKey)
            .filter { it.isDeclaration }
            .associate { it.fieldKey to (it.tableName to it.columnName) }

    private fun tableGroupFingerprintOf(entries: List<SnapshotTableGroupEntry>): Map<String, TableGroupFingerprint> =
        entries.associate {
            it.tableName to TableGroupFingerprint(it.role, it.parentTableName, it.joinColumn, it.displayName, it.sortNo)
        }

    private fun currentTableGroupFingerprint(def: FormDefRow): Map<String, TableGroupFingerprint> =
        groupRepo
            .listByFormKey(def.formKey)
            .associate {
                it.tableName to TableGroupFingerprint(it.role.name, it.parentTableName, it.joinColumn, it.displayName, it.sortNo)
            }

    /** 表组脏稿指纹（排除 structureVersion——结构版本漂移由发布校验 #11 承担，不混入草稿变更） */
    private data class TableGroupFingerprint(
        val role: String,
        val parentTableName: String?,
        val joinColumn: String?,
        val displayName: String?,
        val sortNo: Int,
    )

    /** 上版快照扁平字段集（行缺失/解析失败降级 null——防呆放行发布，原仓口径）*/
    private fun previousFieldsOf(def: FormDefRow): List<SnapshotField>? = previousPayloadOf(def)?.let(::decodedFields)

    private fun decodedFields(payload: SnapshotPayload): List<SnapshotField>? =
        runCatching { SnapshotAssembler.fieldsOf(payload) }.getOrNull()

    private fun previousPayloadOf(def: FormDefRow): SnapshotPayload? {
        if (def.currentVersion == 0) return null
        val row = versionRepo.findByVersion(def.formKey, def.currentVersion) ?: return null
        return runCatching { SnapshotAssembler.parse(row.snapshot) }.getOrNull()
    }

    /**
     * 结构版本集来源表（R15-2）：
     * 表组在场 = 流程表单优先表组取（MANAGED/ASSOC 无绑定行也进版本集）；无表组走旧口径
     * （绑定反查——独立表单零回归）。
     */
    private fun tableEntriesOf(
        bindings: List<FieldBindingRow>,
        tableGroup: List<FormTableGroupRow>,
    ): List<TableRegistryRow> =
        tableRegistry.entriesOf(
            if (tableGroup.isNotEmpty()) tableGroup.map { it.tableName }.distinct() else bindings.map { it.tableName }.distinct(),
        )

    /** 表组快照投影（结构版本随发布时注册中心现状冻结；#16 悬空闸上游已拦，getValue fail-fast）*/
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
