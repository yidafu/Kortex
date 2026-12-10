package dev.yidafu.kortex.design.dict.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.DictItem
import dev.yidafu.kortex.design.api.model.DictItemCreate
import dev.yidafu.kortex.design.api.model.DictItemMove
import dev.yidafu.kortex.design.api.model.DictItemNode
import dev.yidafu.kortex.design.api.model.DictItemUpdate
import dev.yidafu.kortex.design.api.model.DictItemsBatch
import dev.yidafu.kortex.design.api.model.DictItemsBatchQuery
import dev.yidafu.kortex.design.api.model.DictMeta
import dev.yidafu.kortex.design.api.model.DictReference
import dev.yidafu.kortex.design.api.model.DictType
import dev.yidafu.kortex.design.api.model.DictTypeCreate
import dev.yidafu.kortex.design.api.model.DictTypePage
import dev.yidafu.kortex.design.api.model.DictTypeStatusResult
import dev.yidafu.kortex.design.api.model.DictTypeUpdate
import dev.yidafu.kortex.design.api.model.StatusChangeRequest
import dev.yidafu.kortex.design.api.rest.AggregateDictsApi
import dev.yidafu.kortex.design.api.rest.DictTypesApi
import dev.yidafu.kortex.design.dict.core.DictAdminService
import dev.yidafu.kortex.design.dict.core.DictBatchQueryCmd
import dev.yidafu.kortex.design.dict.core.DictItemCreateCmd
import dev.yidafu.kortex.design.dict.core.DictItemNodeDto
import dev.yidafu.kortex.design.dict.core.DictItemUpdateCmd
import dev.yidafu.kortex.design.dict.core.DictQueryService
import dev.yidafu.kortex.design.dict.core.DictTypeCreateCmd
import dev.yidafu.kortex.design.dict.core.DictTypeUpdateCmd
import dev.yidafu.kortex.design.dict.domain.table.DictItemRow
import dev.yidafu.kortex.design.dict.domain.table.DictStatus
import dev.yidafu.kortex.design.dict.domain.table.DictStructure
import dev.yidafu.kortex.design.dict.domain.table.DictTypeRow
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /dict-types*（管理面 9 端点）+ /dicts*（聚合面 3 端点——四查法）控制器（C1 收口）。
 * 结构校验在服务层；此处仅 wire↔domain 映射与枚举换轨。
 */

@RestController
class DictTypesController(
    private val admin: DictAdminService,
) : DictTypesApi {
    override fun listDictTypes(
        page: Int,
        size: Int,
        status: String?,
        structure: String?,
        keyword: String?,
    ): ResponseEntity<DictTypePage> {
        val (rows, total) =
            admin.listTypes(
                page,
                size,
                status?.let { enumOf<DictStatus>(it) },
                structure?.let { enumOf<DictStructure>(it) },
                keyword,
            )
        val safeSize = size.coerceIn(1, 200)
        return ResponseEntity.ok(
            DictTypePage(
                items = rows.map { it.toWire() },
                page = page.coerceAtLeast(1),
                propertySize = safeSize,
                total = total,
                totalPages = if (total == 0L) 0 else ((total + safeSize - 1) / safeSize).toInt(),
            ),
        )
    }

    override fun createDictType(
        dictTypeCreate: DictTypeCreate,
        idempotencyKey: String?,
    ): ResponseEntity<DictType> =
        ResponseEntity.ok(
            admin
                .createType(
                    DictTypeCreateCmd(
                        dictKey = dictTypeCreate.dictKey,
                        name = dictTypeCreate.name,
                        structure = enumOf<DictStructure>(dictTypeCreate.structure.value),
                        description = dictTypeCreate.description,
                    ),
                    actor = "t",
                ).toWire(),
        )

    override fun getDictType(dictKey: String): ResponseEntity<DictType> = ResponseEntity.ok(admin.getType(dictKey).toWire())

    override fun updateDictType(
        dictKey: String,
        dictTypeUpdate: DictTypeUpdate,
    ): ResponseEntity<DictType> =
        ResponseEntity.ok(
            admin
                .updateType(
                    dictKey,
                    DictTypeUpdateCmd(
                        name = dictTypeUpdate.name,
                        description = dictTypeUpdate.description,
                        structure = dictTypeUpdate.structure?.let { enumOf<DictStructure>(it.value) },
                        expectedVersion = dictTypeUpdate.version,
                    ),
                    actor = "t",
                ).toWire(),
        )

    override fun changeDictTypeStatus(
        dictKey: String,
        statusChangeRequest: StatusChangeRequest,
    ): ResponseEntity<DictTypeStatusResult> {
        val (row, references) =
            admin.changeTypeStatus(dictKey, enumOf<DictStatus>(statusChangeRequest.status.value), statusChangeRequest.version, "t")
        return ResponseEntity.ok(
            DictTypeStatusResult(
                dictType = row.toWire(),
                references =
                    references.map { (formKey, fieldKey) ->
                        DictReference(formKey = formKey, fieldKey = fieldKey)
                    },
            ),
        )
    }

    override fun listDictItems(
        dictKey: String,
        includeDisabled: Boolean,
    ): ResponseEntity<List<DictItem>> = ResponseEntity.ok(admin.listItems(dictKey, includeDisabled).map { it.toWire() })

    override fun createDictItem(
        dictKey: String,
        dictItemCreate: DictItemCreate,
        idempotencyKey: String?,
    ): ResponseEntity<DictItem> =
        ResponseEntity.ok(
            admin
                .createItem(
                    dictKey,
                    DictItemCreateCmd(
                        itemCode = dictItemCreate.itemCode,
                        label = dictItemCreate.label,
                        parentCode = dictItemCreate.parentCode,
                        sortNo = dictItemCreate.sortNo,
                        extJson = dictItemCreate.extJson,
                    ),
                    actor = "t",
                ).toWire(),
        )

    override fun updateDictItem(
        dictKey: String,
        itemCode: String,
        dictItemUpdate: DictItemUpdate,
    ): ResponseEntity<DictItem> =
        ResponseEntity.ok(
            admin
                .updateItem(
                    dictKey,
                    itemCode,
                    DictItemUpdateCmd(
                        label = dictItemUpdate.label,
                        sortNo = dictItemUpdate.sortNo,
                        status = dictItemUpdate.status?.let { enumOf<DictStatus>(it.value) },
                        extJson = dictItemUpdate.extJson,
                        expectedVersion = dictItemUpdate.version,
                    ),
                    actor = "t",
                ).toWire(),
        )

    override fun moveDictItem(
        dictKey: String,
        itemCode: String,
        dictItemMove: DictItemMove,
    ): ResponseEntity<DictItem> =
        ResponseEntity.ok(
            admin.moveItem(dictKey, itemCode, dictItemMove.parentCode, dictItemMove.version, "t").toWire(),
        )
}

@RestController
class DictsController(
    private val query: DictQueryService,
) : AggregateDictsApi {
    override fun getDictMeta(dictKey: String): ResponseEntity<DictMeta> {
        val (type, maxDepth) = query.meta(dictKey)
        return ResponseEntity.ok(
            DictMeta(
                dictKey = type.dictKey,
                name = type.name,
                structure = DictMeta.Structure.valueOf(type.structure.name),
                status = DictMeta.Status.valueOf(type.status.name),
                maxDepth = maxDepth,
            ),
        )
    }

    override fun getDictItems(
        dictKey: String,
        mode: String,
        parentCode: String?,
        includeDisabled: Boolean,
    ): ResponseEntity<List<DictItemNode>> =
        ResponseEntity.ok(
            query.items(dictKey, mode, parentCode, includeDisabled).map { it.toWire() },
        )

    override fun batchQueryDictItems(dictItemsBatchQuery: DictItemsBatchQuery): ResponseEntity<DictItemsBatch> =
        ResponseEntity.ok(
            DictItemsBatch(
                items =
                    query
                        .batch(
                            DictBatchQueryCmd(
                                dictKeys = dictItemsBatchQuery.dictKeys,
                                includeDisabled = dictItemsBatchQuery.includeDisabled ?: false,
                            ),
                        ).mapValues { (_, nodes) -> nodes.map { it.toWire() } },
            ),
        )
}

// ---------------------------------------------------------------- domain → wire

private fun OffsetDateTime.toKotlinInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())

internal fun DictTypeRow.toWire(): DictType =
    DictType(
        id = id,
        dictKey = dictKey,
        name = name,
        structure = DictType.Structure.valueOf(structure.name),
        status = DictType.Status.valueOf(status.name),
        versionNo = versionNo,
        description = description,
        createTime = createTime.toKotlinInstant(),
        updateTime = updateTime.toKotlinInstant(),
    )

internal fun DictItemRow.toWire(): DictItem =
    DictItem(
        id = id,
        dictKey = dictKey,
        itemCode = itemCode,
        label = label,
        parentCode = parentCode,
        sortNo = sortNo,
        status = DictItem.Status.valueOf(status.name),
        versionNo = versionNo,
        extJson = extJson,
    )

internal fun DictItemNodeDto.toWire(): DictItemNode =
    DictItemNode(
        code = code,
        label = label,
        parentCode = parentCode,
        status = if (enabled) DictItemNode.Status.ENABLED else DictItemNode.Status.DISABLED,
        ext = ext,
        children = children?.map { it.toWire() },
    )

private inline fun <reified E : Enum<E>> enumOf(value: String): E =
    runCatching { enumValueOf<E>(value) }.getOrElse {
        throw KortexException(ErrorCodes.VALIDATION_FAILED, "枚举取值非法：$value")
    }
