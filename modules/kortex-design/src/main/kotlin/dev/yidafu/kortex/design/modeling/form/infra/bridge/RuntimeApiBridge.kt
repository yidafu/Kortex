package dev.yidafu.kortex.design.modeling.form.infra.bridge

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FieldNode
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FormSnapshot
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.wotype.core.WoTypeQueryService
import dev.yidafu.kortex.runtime.api.BindingView
import dev.yidafu.kortex.runtime.api.DocumentRelApi
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.SnapshotBlockView
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.WoTypeApi
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/*
 * runtime.api 端口生产桥接适配器（切片 C9——app 装配层桥 design 域落位；域间零编译依赖经 kortex-api
 * 手写契约包，@Component 扫描生效即 RuntimePortDefaults 缺席 stub @ConditionalOnMissingBean 让位）。
 * 两端口：
 *  - WoTypeApi.getPrefixByForm：发号前置校验（wotype 前缀读面复用 WoTypeQueryService
 *    launchable 同谓词：节点存在 ∧ 二/三级 ∧ 祖先启用 ∧ 有 prefix；缺一 = null → runtime 拒绝发起）。
 *  - FormSnapshotApi：publishedSnapshot（最新发布快照——未发布 42241）/ snapshotOf（businessKey 钉版
 *    经 DocumentRelApi 反查 rel 链接，runtime 供给）/ snapshotForTable（表名→绑定反查，WB4
 *    数据查询列集权威源）/ snapshotsOf（批量富化 slaKey——rel 批查 + formKey 去重装载）。
 *  跨域数据一律经本域仓储直查（FormDef/FormVersion/FieldBinding/wotype 仓），不触 runtime 表。
 */

@Component
class WoTypeApiBridge(
    private val defRepo: FormDefRepository,
    private val woTypeQuery: WoTypeQueryService,
) : WoTypeApi {
    /** 表单绑定工单类型前缀（launchable 同谓词 fail-closed；def 缺席/未绑类型/不可发起 = null） */
    @Transactional(readOnly = true)
    override fun getPrefixByForm(formKey: String): String? {
        val def = defRepo.findByKey(formKey) ?: return null
        val typeCode = def.woTypeCode ?: return null
        val node = woTypeQuery.get(typeCode) ?: return null
        return node.prefix.takeIf { woTypeQuery.isLaunchable(typeCode) }
    }
}

@Component
class FormSnapshotApiBridge(
    private val defRepo: FormDefRepository,
    private val versionRepo: FormVersionRepository,
    private val bindingRepo: FieldBindingRepository,
    // 独立运行期（kortex-runtime 缺席）= null：snapshotOf/snapshotsOf 按 40490/空映射降级
    @Autowired(required = false) private val relApi: DocumentRelApi?,
) : FormSnapshotApi {
    /** 最新发布快照（未发布/版本行缺席 = 42241/40426 语义——运行态发起前置拒绝面） */
    @Transactional(readOnly = true)
    override fun publishedSnapshot(formKey: String): PublishedSnapshot {
        val def = defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        if (def.status != FormStatus.PUBLISHED || def.currentVersion == 0) {
            throw KortexException(FormErrorCodes.FORM_NOT_PUBLISHED, "表单未发布，拒绝发起：$formKey")
        }
        return loadOrNull(def.formKey, def.currentVersion, requirePublishConfig = true)
            ?: throw KortexException(FormErrorCodes.FORM_VERSION_NOT_FOUND, "表单版本不存在：$formKey#${def.currentVersion}")
    }

    /** 单据钉版快照（rel 链接锚定创建时版本；单据查无 = 40490——端口契约语义） */
    @Transactional(readOnly = true)
    override fun snapshotOf(businessKey: String): PublishedSnapshot = snapshotOf(businessKey, requirePublishConfig = false)

    @Transactional(readOnly = true)
    override fun snapshotForWrite(businessKey: String): PublishedSnapshot = snapshotOf(businessKey, requirePublishConfig = true)

    private fun snapshotOf(
        businessKey: String,
        requirePublishConfig: Boolean,
    ): PublishedSnapshot {
        val rel = relApi?.relOf(businessKey) ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "单据不存在：$businessKey")
        val def = defRepo.findByKey(rel.formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：${rel.formKey}")
        return loadOrNull(def.formKey, rel.formVersion, requirePublishConfig)
            ?: throw KortexException(FormErrorCodes.FORM_VERSION_NOT_FOUND, "表单版本不存在：${rel.formKey}#${rel.formVersion}")
    }

    /** 批量按表单键和版本去重。查无或解析失败的键不入 map。 */
    @Transactional(readOnly = true)
    override fun snapshotsOf(businessKeys: Collection<String>): Map<String, PublishedSnapshot> {
        val rels = relApi?.relsOf(businessKeys) ?: return emptyMap()
        if (rels.isEmpty()) return emptyMap()
        val byVersion = HashMap<Pair<String, Int>, PublishedSnapshot?>()
        val result = mutableMapOf<String, PublishedSnapshot>()
        for ((businessKey, rel) in rels) {
            val versionKey = rel.formKey to rel.formVersion
            val snapshot =
                when {
                    byVersion.containsKey(versionKey) -> byVersion[versionKey]
                    else -> loadOrNull(rel.formKey, rel.formVersion).also { byVersion[versionKey] = it }
                } ?: continue
            result[businessKey] = snapshot
        }
        return result
    }

    /** 表名反查发布快照（R6 一表单族一表组——绑定行反查 formKey；未绑定/未发布 = null 降级 404 族） */
    @Transactional(readOnly = true)
    override fun snapshotForTable(tableName: String): PublishedSnapshot? {
        val candidateFormKeys = bindingRepo.listByTableName(tableName).map { it.formKey }.distinct()
        for (formKey in candidateFormKeys) {
            val def = defRepo.findByKey(formKey) ?: continue
            val snapshot = loadOrNull(def.formKey, def.currentVersion) ?: continue
            // 消费侧 memberOf 同判据前置——发布快照绑定清单确含该表才返回（草稿重绑漂移防御）
            if (snapshot.bindings.any { it.tableName == tableName }) return snapshot
        }
        return null
    }

    // ------------------------------------------------------------ 内部装配

    /**
     * 版本行 → PublishedSnapshot（缺 version 入参 = 当前发布版；行缺席/解析失败 = null 降级）。
     * 解码失败各层（行缺席 / 版本 0 / 载荷脏 / 定义缺席）均退化为 null 的卫语句链。
     */
    @Suppress("ReturnCount")
    private fun loadOrNull(
        formKey: String,
        version: Int,
        requirePublishConfig: Boolean = false,
    ): PublishedSnapshot? {
        if (version == 0) return null
        val row = versionRepo.findByVersion(formKey, version) ?: return null
        val payload = runCatching { SnapshotAssembler.parse(row.snapshot) }.getOrNull() ?: return null
        val snapshot =
            runCatching {
                KJson.default.decodeFromJsonElement(FormSnapshot.serializer(), payload.json)
            }.getOrNull() ?: return null
        val def = defRepo.findByKey(formKey) ?: return null
        if (requirePublishConfig && payload.publishConfig == null) {
            throw KortexException(
                FormErrorCodes.FORM_VERSION_NOT_FOUND,
                "表单版本缺少历史发布配置，请核验该版本的配置后处理：$formKey#$version",
            )
        }
        return PublishedSnapshot(
            formKey = snapshot.formKey,
            version = snapshot.version,
            woTypeCode = snapshot.woTypeCode ?: def.woTypeCode,
            bizPrefix = snapshot.bizPrefix,
            fields =
                FieldNode.flatten(snapshot.fields).map {
                    SnapshotFieldView(
                        fieldKey = it.fieldKey,
                        label = it.label,
                        dataType = it.dataType,
                        widget = it.widget,
                        required = it.required,
                        parentFieldKey = it.parentFieldKey,
                        groupName = it.groupName,
                        span = it.span,
                        dictKey = it.dictKey,
                        semanticRole = it.semanticRole,
                        sensitivityLevel = it.sensitivityLevel,
                        extJson = it.extJson,
                    )
                },
            // R15-6 渲染包结构段——块目录随 form_version 冻结（发布快照 blocks 段投影）
            blocks = snapshot.blocks.map { SnapshotBlockView(it.blockKey, it.title, it.sortNo, it.columns) },
            bindings = snapshot.bindings.map { BindingView(it.fieldKey, it.tableName, it.columnName) },
            tableVersions = snapshot.tableVersions,
            publishConfig = payload.publishConfig ?: PublishConfigView(),
        )
    }
}
