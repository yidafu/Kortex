package dev.yidafu.kortex.flow.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.BpmnPublishRequest
import dev.yidafu.kortex.design.api.model.BpmnValidateRequest
import dev.yidafu.kortex.design.api.model.DefinitionDetail
import dev.yidafu.kortex.design.api.model.DefinitionPage
import dev.yidafu.kortex.design.api.model.DraftSaveRequest
import dev.yidafu.kortex.design.api.model.DraftSaveView
import dev.yidafu.kortex.design.api.model.ProcessDefinition
import dev.yidafu.kortex.design.api.model.ProcessDefinitionStatusRequest
import dev.yidafu.kortex.design.api.model.PublishIssue
import dev.yidafu.kortex.design.api.model.PublishResult
import dev.yidafu.kortex.design.api.model.ValidationReport
import dev.yidafu.kortex.design.api.model.VersionDetail
import dev.yidafu.kortex.design.api.model.VersionPage
import dev.yidafu.kortex.design.api.model.VersionSummary
import dev.yidafu.kortex.design.api.rest.ProcessDefinitionsApi
import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.CompilerOptions
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.ProcessCompilerPort
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.core.definition.PublishResult as CorePublishResult
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.domain.repository.ProcessDefRow
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessVersionRow
import kotlinx.datetime.Instant
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * F1 定义面 web 薄层（流程域 §2.10 契约——定义面随 F1 进 design.yaml；R15-3 起 PUT draft 草稿轴
 * 在场〔流程表单设计核心设计 §5——绑定/分派 moddle 扩展唯一草稿源〕；POST 创建 / versions diff
 * 仍裁二期，spec 清单已注记）。
 * actor 面：定义面端点无 X-Actor-Id 头形参——ActorContext 过滤器装配位取用，缺省机器主体。
 * IR 不进契约（§2.10 明文）：VersionDetail 只回 XML / irHash / snapshotRef。
 */

@RestController
class FlowDefinitionController(
    private val definitions: FlowDefinitionService,
    private val drafts: ProcessDraftService,
    private val compiler: ProcessCompilerPort,
    private val bindingValidator: PublishBindingValidator,
    private val repo: ProcessDefinitionRepository,
    private val tx: TransactionExecutor,
) : ProcessDefinitionsApi {
    override fun listProcessDefinitions(
        page: Int,
        size: Int,
        source: String?,
        categoryKey: String?,
        status: String?,
    ): ResponseEntity<DefinitionPage> {
        val (rows, total) = tx.inTransaction { repo.listDefs(page, size, source, categoryKey, status) }
        val latestByDef = tx.inTransaction { rows.associate { it.processDefKey to repo.latestPublishedVersion(it.processDefKey)?.version } }
        return ResponseEntity.ok(
            DefinitionPage(
                items = rows.map { it.toWire(latestByDef[it.processDefKey]) },
                page = page,
                propertySize = size,
                total = total,
                totalPages = totalPages(total, size),
            ),
        )
    }

    override fun getProcessDefinition(defKey: String): ResponseEntity<DefinitionDetail> {
        val def = requireDef(defKey)
        val latest = tx.inTransaction { repo.latestPublishedVersion(defKey) }
        return ResponseEntity.ok(
            DefinitionDetail(
                defKey = def.processDefKey,
                name = def.name,
                categoryKey = def.categoryKey,
                description = def.description,
                status = enumOf(def.status, DefinitionDetail.Status::valueOf),
                source = enumOf(def.source, DefinitionDetail.Source::valueOf),
                latestVersion = latest?.version,
                createTime = null,
                updateTime = null,
                latestIrHash = latest?.irHash,
                publishedAt = latest?.publishedAt?.toWireInstant(),
            ),
        )
    }

    override fun listProcessDefinitionVersions(
        defKey: String,
        page: Int,
        size: Int,
    ): ResponseEntity<VersionPage> {
        requireDef(defKey)
        val all = tx.inTransaction { repo.listVersions(defKey) }
        val items = all.drop((page - 1) * size).take(size).map { it.toWireSummary(defKey) }
        return ResponseEntity.ok(
            VersionPage(
                items = items,
                page = page,
                propertySize = size,
                total = all.size.toLong(),
                totalPages = totalPages(all.size.toLong(), size),
            ),
        )
    }

    override fun getProcessDefinitionVersion(
        defKey: String,
        version: Int,
    ): ResponseEntity<VersionDetail> {
        requireDef(defKey)
        val row =
            tx.inTransaction { repo.findVersion(defKey, version) }
                ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "定义版本不存在：$defKey#$version")
        return ResponseEntity.ok(
            VersionDetail(
                defKey = defKey,
                version = row.version,
                bpmnXml = row.bpmnXml,
                irHash = row.irHash,
                ext = null,
                flowConfig = null,
                snapshotRef = "$defKey#${row.version}",
                compilerVersion = row.compilerVersion,
                publishedAt = row.publishedAt?.toWireInstant(),
            ),
        )
    }

    /** 显式校验（保存档口径——编译器本地族 + V2 跨域绑定族，零副作用不发发布写） */
    override fun validateProcessDefinition(
        defKey: String,
        bpmnValidateRequest: BpmnValidateRequest,
    ): ResponseEntity<ValidationReport> {
        val outcome = compiler.compile(bpmnValidateRequest.bpmnXml, CompilerOptions(expectedProcessKey = defKey))
        val bindingIssues = outcome.ir?.let { bindingValidator.validate(it) }.orEmpty()
        val issues = outcome.issues + bindingIssues
        return ResponseEntity.ok(
            ValidationReport(
                valid = issues.none { it.level == CompileIssueLevel.ERROR },
                issues = issues.map { it.toWire() },
            ),
        )
    }

    override fun publishProcessDefinition(
        defKey: String,
        bpmnPublishRequest: BpmnPublishRequest,
        idempotencyKey: String?,
    ): ResponseEntity<PublishResult> {
        val result: CorePublishResult =
            definitions.publish(defKey, bpmnPublishRequest.bpmnXml, compilerVersion = "", actor = actorOf())
        return ResponseEntity.ok(
            PublishResult(
                published = true,
                issues =
                    result.warnings.map {
                        PublishIssue(checkId = "PUBLISH_WARNING", level = PublishIssue.Level.WARN, message = it, fieldKey = null)
                    },
                version = result.version,
                irHash = result.irHash,
                firstPublish = result.version == 1,
                hasInFlightInstances = false,
            ),
        )
    }

    override fun changeProcessDefinitionStatus(
        defKey: String,
        processDefinitionStatusRequest: ProcessDefinitionStatusRequest,
    ): ResponseEntity<ProcessDefinition> {
        val toStatus =
            when (processDefinitionStatusRequest.action) {
                ProcessDefinitionStatusRequest.Action.SUSPEND -> ProcessDefRow.STATUS_SUSPENDED
                ProcessDefinitionStatusRequest.Action.ACTIVATE -> ProcessDefRow.STATUS_PUBLISHED
            }
        definitions.changeStatus(defKey, toStatus, actorOf())
        val def = requireDef(defKey)
        return ResponseEntity.ok(
            ProcessDefinition(
                defKey = def.processDefKey,
                name = def.name,
                categoryKey = def.categoryKey,
                description = def.description,
                status = enumOf(def.status, ProcessDefinition.Status::valueOf),
                source = enumOf(def.source, ProcessDefinition.Source::valueOf),
                latestVersion = tx.inTransaction { repo.latestPublishedVersion(defKey)?.version },
                draftVersionNo = def.draftVersionNo,
                createTime = null,
                updateTime = null,
            ),
        )
    }

    /** 草稿保存（R15 §5——编译保存档 PARSE 恒 ERROR 拒存 + draft_version_no CAS 40980；42304/40980/40412） */
    override fun saveProcessDefinitionDraft(
        defKey: String,
        draftSaveRequest: DraftSaveRequest,
    ): ResponseEntity<DraftSaveView> {
        val nextVersion = drafts.saveDraft(defKey, draftSaveRequest.bpmnXml, draftSaveRequest.draftVersionNo, actorOf())
        return ResponseEntity.ok(DraftSaveView(draftVersionNo = nextVersion))
    }

    // ------------------------------------------------------------ 内部装配

    private fun requireDef(defKey: String) =
        tx.inTransaction { repo.findDef(defKey) }
            ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "定义不存在：$defKey")

    private fun ProcessDefRow.toWire(latestVersion: Int?): ProcessDefinition =
        ProcessDefinition(
            defKey = processDefKey,
            name = name,
            categoryKey = categoryKey,
            description = description,
            status = enumOf(status, ProcessDefinition.Status::valueOf),
            source = enumOf(source, ProcessDefinition.Source::valueOf),
            latestVersion = latestVersion,
            draftVersionNo = draftVersionNo,
            createTime = null,
            updateTime = null,
        )

    private fun ProcessVersionRow.toWireSummary(defKey: String): VersionSummary =
        VersionSummary(
            defKey = defKey,
            version = version,
            irHash = irHash,
            publishedAt = publishedAt?.toWireInstant(),
            publishedBy = null,
            compilerVersion = compilerVersion,
        )

    private fun CompileIssue.toWire(): PublishIssue =
        PublishIssue(
            checkId = rule,
            level = if (level == CompileIssueLevel.ERROR) PublishIssue.Level.ERROR else PublishIssue.Level.WARN,
            message = message,
            fieldKey = elementId,
        )

    private fun actorOf(): String = ActorContext.get()?.username ?: "sys:flow-console"

    private fun totalPages(
        total: Long,
        size: Int,
    ): Int = ((total + size - 1) / size).toInt()

    /** 词表值 → 枚举安全窄化（库值越表 = null 而非抛——读面宽容） */
    private inline fun <reified E : Enum<E>> enumOf(
        value: String,
        parse: (String) -> E,
    ): E? = runCatching { parse(value) }.getOrNull()

    private fun java.time.OffsetDateTime.toWireInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())
}
