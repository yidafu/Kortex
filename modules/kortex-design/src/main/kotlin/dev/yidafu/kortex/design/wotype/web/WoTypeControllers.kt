package dev.yidafu.kortex.design.wotype.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.StatusChangeRequest
import dev.yidafu.kortex.design.api.model.WoType
import dev.yidafu.kortex.design.api.model.WoTypeBoundForm
import dev.yidafu.kortex.design.api.model.WoTypeCreate
import dev.yidafu.kortex.design.api.model.WoTypeNode
import dev.yidafu.kortex.design.api.model.WoTypeUpdate
import dev.yidafu.kortex.design.api.rest.AggregateWoTypesApi
import dev.yidafu.kortex.design.api.rest.WoTypesApi
import dev.yidafu.kortex.design.wotype.core.WoTypeAdminService
import dev.yidafu.kortex.design.wotype.core.WoTypeAggregateService
import dev.yidafu.kortex.design.wotype.core.WoTypeCreateCmd
import dev.yidafu.kortex.design.wotype.core.WoTypeNodeDto
import dev.yidafu.kortex.design.wotype.core.WoTypeUpdateCmd
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeSource
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /wo-types*（管理面 5 端点）+ /wo-types/tree·children·{code}/form（聚合面 3 端点）控制器（C1 收口）。
 */

@RestController
class WoTypesController(
    private val admin: WoTypeAdminService,
) : WoTypesApi {
    override fun getWoTypeTree(
        mode: String?,
        parentCode: String?,
        source: String?,
    ): ResponseEntity<List<WoType>> =
        ResponseEntity.ok(
            admin
                .tree(
                    mode ?: "ENABLED",
                    parentCode,
                    source?.let { enumOf<WoTypeSource>(it) },
                ).map { it.toWire() },
        )

    override fun createWoType(
        woTypeCreate: WoTypeCreate,
        idempotencyKey: String?,
    ): ResponseEntity<WoType> =
        ResponseEntity.ok(
            admin
                .create(
                    WoTypeCreateCmd(
                        typeCode = woTypeCreate.typeCode,
                        name = woTypeCreate.name,
                        parentCode = woTypeCreate.parentCode,
                        prefix = woTypeCreate.prefix,
                        sortNo = woTypeCreate.sortNo,
                    ),
                    actor = "t",
                ).toWire(),
        )

    override fun getWoType(typeCode: String): ResponseEntity<WoType> = ResponseEntity.ok(admin.get(typeCode).toWire())

    override fun updateWoType(
        typeCode: String,
        woTypeUpdate: WoTypeUpdate,
    ): ResponseEntity<WoType> =
        ResponseEntity.ok(
            admin
                .update(
                    typeCode,
                    WoTypeUpdateCmd(name = woTypeUpdate.name, sortNo = woTypeUpdate.sortNo, expectedVersion = woTypeUpdate.version),
                    actor = "t",
                ).toWire(),
        )

    override fun changeWoTypeStatus(
        typeCode: String,
        statusChangeRequest: StatusChangeRequest,
    ): ResponseEntity<WoType> =
        ResponseEntity.ok(
            admin.changeStatus(typeCode, enumOf<WoTypeStatus>(statusChangeRequest.status.value), statusChangeRequest.version, "t").toWire(),
        )
}

@RestController
class WoTypesAggregateController(
    private val aggregate: WoTypeAggregateService,
) : AggregateWoTypesApi {
    override fun getWoTypeMetaTree(scope: String): ResponseEntity<List<WoTypeNode>> =
        ResponseEntity.ok(aggregate.metaTree(scope).map { it.toWire() })

    override fun getWoTypeChildren(parentCode: String): ResponseEntity<List<WoTypeNode>> =
        ResponseEntity.ok(aggregate.children(parentCode).map { it.toWire() })

    override fun getWoTypeBoundForm(typeCode: String): ResponseEntity<WoTypeBoundForm> {
        // 未绑定 = 信封 data null（converter null 体通道）；类型不存在 40422
        val bound: WoTypeBoundForm? = aggregate.boundForm(typeCode)?.let { WoTypeBoundForm(formKey = it.formKey, name = it.formName) }
        return ResponseEntity.ok().body(bound)
    }
}

// ---------------------------------------------------------------- domain → wire

internal fun WoTypeRow.toWire(): WoType =
    WoType(
        typeCode = typeCode,
        name = name,
        parentCode = parentCode,
        level = level,
        sortNo = sortNo,
        status = WoType.Status.valueOf(status.name),
        versionNo = versionNo,
        prefix = prefix,
        source = WoType.Source.valueOf(source.name),
    )

internal fun WoTypeNodeDto.toWire(): WoTypeNode =
    WoTypeNode(
        typeCode = typeCode,
        name = name,
        level = level,
        parentCode = parentCode,
        sortNo = sortNo,
        status = if (enabled) WoTypeNode.Status.ENABLED else WoTypeNode.Status.DISABLED,
        prefix = prefix,
        children = children.map { it.toWire() },
    )

private inline fun <reified E : Enum<E>> enumOf(value: String): E =
    runCatching { enumValueOf<E>(value) }.getOrElse {
        throw KortexException(ErrorCodes.VALIDATION_FAILED, "枚举取值非法：$value")
    }
