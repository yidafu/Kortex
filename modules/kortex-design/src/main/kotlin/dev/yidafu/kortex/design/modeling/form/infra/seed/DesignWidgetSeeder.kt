package dev.yidafu.kortex.design.modeling.form.infra.seed

import dev.yidafu.kortex.design.modeling.form.domain.repository.FormWidgetRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/*
 * BUILTIN 组件幂等预置（行为对齐原仓 DesignWidgetSeeder；K2 落位形态随表结构子域
 * TableSeedCatalog/ensureSeeded 先例 = @EventListener(ApplicationReadyEvent)）：
 * 不存在 → 插入（source=BUILTIN）；存在且 BUILTIN → 仅刷新结构列（dataTypes/defaultFor/
 * dictStructure/configSchema——随平台 seed 演进），保留人工元数据与启停；CUSTOM/PLUGIN 行不动。
 */

@Component
class DesignWidgetSeeder(
    private val repo: FormWidgetRepository,
) {
    private val log = LoggerFactory.getLogger(DesignWidgetSeeder::class.java)

    @EventListener(ApplicationReadyEvent::class)
    @Transactional
    fun ensureSeeded() {
        val actor = "system"
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        WidgetSeedCatalog.seeds.forEach { seed ->
            val existing = repo.findByKey(seed.widgetKey)
            when {
                existing == null -> {
                    repo.insertSeed(
                        seed.widgetKey,
                        seed.name,
                        seed.category,
                        seed.sortNo,
                        seed.dataTypes,
                        seed.defaultFor,
                        seed.dictStructure,
                        seed.configSchema,
                        actor,
                        now,
                    )
                }

                existing.source == WidgetSource.BUILTIN -> {
                    repo.refreshSeedStructure(
                        existing.id,
                        seed.dataTypes,
                        seed.defaultFor,
                        seed.dictStructure,
                        seed.configSchema,
                        actor,
                        now,
                    )
                }

                else -> {
                    Unit
                } // CUSTOM/PLUGIN 占位行不动
            }
        }
        log.info("form widget registry seeded: {} builtin entries", WidgetSeedCatalog.seeds.size)
    }
}
