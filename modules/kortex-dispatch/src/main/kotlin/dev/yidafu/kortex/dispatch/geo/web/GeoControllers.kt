package dev.yidafu.kortex.dispatch.geo.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.dispatch.api.model.CoordSystem
import dev.yidafu.kortex.dispatch.api.model.EnableStatus
import dev.yidafu.kortex.dispatch.api.model.GeoImportFailure
import dev.yidafu.kortex.dispatch.api.model.GeoRegion
import dev.yidafu.kortex.dispatch.api.model.GeoRegionImportRequest
import dev.yidafu.kortex.dispatch.api.model.GeoRegionImportResult
import dev.yidafu.kortex.dispatch.api.model.GeoRegionImportRow
import dev.yidafu.kortex.dispatch.api.model.GeoRegionLevel
import dev.yidafu.kortex.dispatch.api.model.GeoRegionPage
import dev.yidafu.kortex.dispatch.api.model.GeoRegionUpsert
import dev.yidafu.kortex.dispatch.api.model.MappingMutationResult
import dev.yidafu.kortex.dispatch.api.model.MappingTargetType as WireMappingTargetType
import dev.yidafu.kortex.dispatch.api.model.MutationImpact
import dev.yidafu.kortex.dispatch.api.model.RegionList
import dev.yidafu.kortex.dispatch.api.model.RegionListMutationResult
import dev.yidafu.kortex.dispatch.api.model.RegionListType
import dev.yidafu.kortex.dispatch.api.model.RegionListUpsert
import dev.yidafu.kortex.dispatch.api.model.RegionOrgMapping
import dev.yidafu.kortex.dispatch.api.model.RegionOrgMappingPage
import dev.yidafu.kortex.dispatch.api.model.RegionOrgMappingUpsert
import dev.yidafu.kortex.dispatch.api.model.RegionType
import dev.yidafu.kortex.dispatch.api.rest.GeoRegionsApi
import dev.yidafu.kortex.dispatch.api.rest.RegionListsApi
import dev.yidafu.kortex.dispatch.api.rest.RegionOrgMappingsApi
import dev.yidafu.kortex.dispatch.geo.core.GeoRegionPatch
import dev.yidafu.kortex.dispatch.geo.core.GeoRegionPayload
import dev.yidafu.kortex.dispatch.geo.core.GeoRegionService
import dev.yidafu.kortex.dispatch.geo.core.RegionListPayload
import dev.yidafu.kortex.dispatch.geo.core.RegionListService
import dev.yidafu.kortex.dispatch.geo.core.RegionOrgMappingService
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow
import dev.yidafu.kortex.dispatch.geo.domain.table.MappingTargetType
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionListRow
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionOrgMappingRow
import java.time.Instant as JavaInstant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.datetime.Instant
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * geo 三控制器（geo/web——生成接口薄协议适配：委托 core + wire 投影；
 * 映射器收编各层根 mapper/ 惯例——域面小直接内联投影函数）。ActorContext 缺省 SYSTEM
 * （机器通道/内部路径），import 双通道 = UPSERT/REPLACE。
 */

@RestController
class RegionListController(
    private val regionListService: RegionListService,
) : RegionListsApi {
    override fun createRegionList(
        regionListUpsert: RegionListUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<RegionList> {
        val row =
            regionListService.create(
                listKey = regionListUpsert.listKey ?: newKey("list"),
                payload = RegionListController.listPayloadOf(regionListUpsert),
                actor = actor(),
            )
        return ResponseEntity.ok(row.toWire(regionListService.countRegions(row.listKey)))
    }

    override fun deleteRegionList(listKey: String): ResponseEntity<MutationImpact> {
        regionListService.delete(listKey)
        return ResponseEntity.ok(MutationImpact(impactHint = "列表已删除：$listKey"))
    }

    override fun getRegionList(listKey: String): ResponseEntity<RegionList> =
        ResponseEntity.ok(regionListService.get(listKey).toWire(regionListService.countRegions(listKey)))

    override fun listRegionLists(): ResponseEntity<List<RegionList>> =
        ResponseEntity.ok(regionListService.listAll().map { it.toWire(regionListService.countRegions(it.listKey)) })

    override fun updateRegionList(
        listKey: String,
        regionListUpsert: RegionListUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<RegionListMutationResult> {
        val row =
            regionListService.update(
                listKey = listKey,
                payload = RegionListController.listPayloadOf(regionListUpsert),
                expectedVersionNo = regionListUpsert.versionNo ?: 0,
                actor = actor(),
            )
        return ResponseEntity.ok(
            RegionListMutationResult(list = row.toWire(regionListService.countRegions(listKey)), impactHint = "列表已更新（停用 = 其下区域全退匹配）"),
        )
    }

    companion object {
        fun actor(): String = ActorContext.get()?.username ?: "SYSTEM"

        fun listPayloadOf(regionListUpsert: RegionListUpsert): RegionListPayload =
            RegionListPayload(
                name = regionListUpsert.name,
                description = regionListUpsert.description,
                allowedRegionTypes = regionListUpsert.allowedRegionTypes?.map { it.value },
                status = regionListUpsert.status?.value,
            )

        fun newKey(prefix: String): String = "$prefix-${UUID.randomUUID().toString().take(12)}"

        fun RegionListRow.toWire(regionCount: Long): RegionList =
            RegionList(
                id = id,
                listKey = listKey,
                name = name,
                listType = RegionListType.valueOf(listType.name),
                regionCount = regionCount,
                status = EnableStatus.valueOf(status),
                versionNo = versionNo,
                description = description,
                allowedRegionTypes = allowedRegionTypes?.map { RegionType.valueOf(it) },
            )
    }
}

@RestController
class GeoRegionController(
    private val geoRegionService: GeoRegionService,
) : GeoRegionsApi {
    override fun createGeoRegion(
        geoRegionUpsert: GeoRegionUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<GeoRegion> =
        ResponseEntity.ok(
            geoRegionService
                .create(
                    regionKey = geoRegionUpsert.regionKey ?: RegionListController.newKey("region"),
                    listKey = geoRegionUpsert.listKey,
                    payload = GeoRegionController.regionPayloadOf(geoRegionUpsert),
                    actor = RegionListController.actor(),
                ).toWire(),
        )

    override fun deleteGeoRegion(regionKey: String): ResponseEntity<Unit> {
        geoRegionService.delete(regionKey)
        return ResponseEntity.ok().build()
    }

    override fun getGeoRegion(regionKey: String): ResponseEntity<GeoRegion> = ResponseEntity.ok(geoRegionService.get(regionKey).toWire())

    override fun importGeoRegions(
        geoRegionImportRequest: GeoRegionImportRequest,
        idempotencyKey: String?,
    ): ResponseEntity<GeoRegionImportResult> {
        val actor = RegionListController.actor()
        val failures = mutableListOf<GeoImportFailure>()
        var success = 0
        geoRegionImportRequest.rows.forEachIndexed { index, row ->
            runCatching {
                geoRegionService.create(
                    regionKey = row.regionKey,
                    listKey = geoRegionImportRequest.listKey ?: "ADMIN",
                    payload = GeoRegionController.importRowPayload(row),
                    actor = actor,
                )
                success++
            }.onFailure { ex ->
                failures += GeoImportFailure(index = index, regionKey = row.regionKey, reason = ex.message ?: "导入失败", name = row.name)
            }
        }
        return ResponseEntity.ok(
            GeoRegionImportResult(
                totalCount = geoRegionImportRequest.rows.size,
                successCount = success,
                failureCount = failures.size,
                failures = failures,
            ),
        )
    }

    override fun listGeoRegions(
        page: Int,
        size: Int,
        listKey: String?,
        status: EnableStatus?,
        keyword: String?,
    ): ResponseEntity<GeoRegionPage> {
        val (rows, total) = geoRegionService.page(listKey, null, status?.value, page, size)
        return ResponseEntity.ok(
            GeoRegionPage(
                items = rows.map { it.toWire() },
                page = page,
                propertySize = size,
                total = total,
                totalPages = if (total == 0L) 0 else ((total + size - 1) / size).toInt(),
            ),
        )
    }

    override fun updateGeoRegion(
        regionKey: String,
        geoRegionUpsert: GeoRegionUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<GeoRegion> =
        ResponseEntity.ok(
            geoRegionService
                .update(
                    regionKey = regionKey,
                    patch = GeoRegionController.regionPatchOf(geoRegionUpsert),
                    expectedVersionNo = geoRegionUpsert.versionNo ?: 0,
                    actor = RegionListController.actor(),
                ).toWire(),
        )

    companion object {
        fun regionPayloadOf(upsert: GeoRegionUpsert): GeoRegionPayload =
            GeoRegionPayload(
                name = upsert.name,
                regionType = upsert.regionType.value,
                level = (upsert.level ?: GeoRegionLevel.CUSTOM).value,
                adminCode = upsert.adminCode,
                parentKey = upsert.parentKey,
                geojson = upsert.geojson,
                radiusMeter = upsert.radiusMeter?.toBigDecimal(),
                coordSystem = upsert.coordSystem?.value ?: "GCJ02",
                priority = upsert.priority ?: 0,
            )

        fun importRowPayload(row: GeoRegionImportRow): GeoRegionPayload =
            GeoRegionPayload(
                name = row.name,
                regionType = (row.regionType ?: RegionType.ADMIN).value,
                level = (row.level ?: GeoRegionLevel.DISTRICT).value,
                adminCode = row.adminCode,
                parentKey = row.parentKey,
                geojson = row.geojson,
                radiusMeter = row.radiusMeter?.toBigDecimal(),
                coordSystem = row.coordSystem?.value ?: "GCJ02",
                priority = row.priority ?: 0,
            )

        fun regionPatchOf(upsert: GeoRegionUpsert): GeoRegionPatch =
            GeoRegionPatch(
                name = upsert.name,
                adminCode = upsert.adminCode,
                parentKey = upsert.parentKey,
                geojson = upsert.geojson,
                radiusMeter = upsert.radiusMeter?.toBigDecimal(),
                priority = upsert.priority,
                status = upsert.status?.value,
                effectiveFrom = upsert.effectiveFrom?.toOffsetDateTime(),
                effectiveTo = upsert.effectiveTo?.toOffsetDateTime(),
            )

        fun GeoRegionRow.toWire(): GeoRegion =
            GeoRegion(
                id = id,
                regionKey = regionKey,
                listKey = listKey,
                name = name,
                regionType = RegionType.valueOf(regionType.name),
                level = GeoRegionLevel.valueOf(level.name),
                priority = priority,
                status = EnableStatus.valueOf(status),
                versionNo = versionNo,
                adminCode = adminCode,
                parentKey = parentKey,
                geojson = geojson,
                radiusMeter = radiusMeter?.toDouble(),
                coordSystem = CoordSystem.valueOf(coordSystem),
                effectiveFrom = effectiveFrom?.toInstantKx(),
                effectiveTo = effectiveTo?.toInstantKx(),
            )

        fun Instant.toOffsetDateTime(): OffsetDateTime =
            OffsetDateTime.ofInstant(JavaInstant.ofEpochMilli(toEpochMilliseconds()), ZoneOffset.UTC)

        fun OffsetDateTime.toInstantKx(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())
    }
}

@RestController
class RegionOrgMappingController(
    private val mappingService: RegionOrgMappingService,
) : RegionOrgMappingsApi {
    override fun createRegionOrgMapping(
        regionOrgMappingUpsert: RegionOrgMappingUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<RegionOrgMapping> {
        val row =
            mappingService.create(
                regionKey = regionOrgMappingUpsert.regionKey,
                targetType = regionOrgMappingUpsert.targetType.value,
                targetKey = regionOrgMappingUpsert.targetKey,
                mappingPriority = regionOrgMappingUpsert.mappingPriority ?: 0,
                actor = RegionListController.actor(),
            )
        return ResponseEntity.ok(row.toWire())
    }

    override fun deleteRegionOrgMapping(id: Long): ResponseEntity<MutationImpact> {
        mappingService.delete(id)
        return ResponseEntity.ok(MutationImpact(impactHint = "映射已删除：$id"))
    }

    override fun listRegionOrgMappings(
        page: Int,
        size: Int,
        regionKey: String?,
    ): ResponseEntity<RegionOrgMappingPage> {
        val (rows, total) = mappingService.page(regionKey, page, size)
        return ResponseEntity.ok(
            RegionOrgMappingPage(
                items = rows.map { it.toWire() },
                page = page,
                propertySize = size,
                total = total,
                totalPages = if (total == 0L) 0 else ((total + size - 1) / size).toInt(),
            ),
        )
    }

    override fun updateRegionOrgMapping(
        id: Long,
        regionOrgMappingUpsert: RegionOrgMappingUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<MappingMutationResult> {
        mappingService.update(
            id = id,
            mappingPriority = regionOrgMappingUpsert.mappingPriority ?: 0,
            expectedVersionNo = regionOrgMappingUpsert.versionNo ?: 0,
            actor = RegionListController.actor(),
        )
        val (rows, _) = mappingService.page(regionOrgMappingUpsert.regionKey, 1, 200)
        val row = rows.firstOrNull { it.id == id }
        return ResponseEntity.ok(
            MappingMutationResult(
                mapping =
                    (
                        row ?: RegionOrgMappingRow(
                            id = id,
                            regionKey = regionOrgMappingUpsert.regionKey,
                            targetType =
                                MappingTargetType.valueOf(
                                    regionOrgMappingUpsert.targetType.value,
                                ),
                            targetKey = regionOrgMappingUpsert.targetKey,
                            mappingPriority = regionOrgMappingUpsert.mappingPriority ?: 0,
                            versionNo = (regionOrgMappingUpsert.versionNo ?: 0) + 1,
                        )
                    ).toWire(),
                impactHint = "映射已更新",
            ),
        )
    }

    companion object {
        fun RegionOrgMappingRow.toWire(): RegionOrgMapping =
            RegionOrgMapping(
                id = id,
                regionKey = regionKey,
                targetType = WireMappingTargetType.valueOf(targetType.name),
                targetKey = targetKey,
                mappingPriority = mappingPriority,
                versionNo = versionNo,
            )
    }
}
