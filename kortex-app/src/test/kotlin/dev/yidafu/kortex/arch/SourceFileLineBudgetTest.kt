package dev.yidafu.kortex.arch

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 生产主源码单文件行数预算门禁（2026-12-06，ArchUnit JVM；前端 ArchUnitTS 同款口径落 Kotlin 侧）。
 *
 * 检查面 = modules 各域与 kortex-app 的 src/main/kotlin 全量手写 Kotlin 文件（物理行含注释与空行）。
 * 实现口径：ArchUnit 从 kortex-app 测试类路径导入全仓生产类（app implementation 汇入全部域模块），
 * 经「包路径/源文件名」反查手写主源码树定位物理文件——openapi 生成源与测试类不在手写根内，天然出面。
 *
 * 与 detekt 的分工：detekt `LargeClass`/`TooManyFunctions` 显式关闭（高内聚大形态行数本身不构成
 * 坏味道信号，detekt.yml 有注）；本门禁不判内聚、只防「文件持续膨胀」这一物理事实——超预算即红，
 * 存量例外走 [VETERANS] 棘轮清单逐条写拆分理由，拆分落地条目即退役（Kover 棘轮同款纪律）。
 */
class SourceFileLineBudgetTest {
    @Test
    fun `生产 Kotlin 主源文件行数不超预算`() {
        val repoRootStr =
            System.getProperty("kortex.repo.root")
                ?: error("缺系统属性 kortex.repo.root（kortex-app build.gradle.kts tasks.test 注入仓库根）")
        val repoRoot = Path.of(repoRootStr)
        val sourceIndex = indexMainSources(repoRoot)
        val classes = ClassFileImporter(importOptions()).importPackages(PACKAGE_BASE)

        val linesByRepoRel = mutableMapOf<String, Int>()
        for (clazz in classes) {
            val file = resolveMainSource(clazz, sourceIndex) ?: continue
            val repoRel = repoRoot.relativize(file).toString()
            if (linesByRepoRel.containsKey(repoRel)) continue // 一文件多顶层类去重
            linesByRepoRel[repoRel] = Files.readAllLines(file).size
        }

        // 健全性底线：解析进检查面的手写主源文件数须达全仓量级——类路径/包结构漂移导致的静默空转在此显式变红
        assertTrue(
            linesByRepoRel.size >= MIN_COVERED_FILES,
            "行数门禁覆盖面异常：仅解析到 ${linesByRepoRel.size} 个手写主源文件（下限 $MIN_COVERED_FILES）——" +
                "检查 importPackages 面与源码根索引是否同步（模块新增 / 包结构调整）",
        )

        val violations =
            linesByRepoRel
                .filterKeys { it !in VETERANS }
                .filterValues { it > LINE_BUDGET }
                .map { (repoRel, lines) -> "  超预算：$repoRel = $lines 行 > $LINE_BUDGET" }
                .sorted()

        // 棘轮回落：例外文件随拆分落地降到预算内即失效，条目须同步移除（防清单只增不减）
        val retired =
            VETERANS
                .filterKeys { repoRel -> (linesByRepoRel[repoRel] ?: 0) <= LINE_BUDGET }
                .keys
                .map { "  例外退役：$it 已降到预算内，请从 VETERANS 清单移除条目" }
                .sorted()

        assertTrue(
            violations.isEmpty() && retired.isEmpty(),
            buildString {
                appendLine("主源码单文件行数门禁失败（预算 $LINE_BUDGET 行；存量例外 ${VETERANS.size} 项，退役待处理 ${retired.size} 项）：")
                violations.forEach(::appendLine)
                retired.forEach(::appendLine)
            },
        )
    }

    /** 类路径导入面：测试源集与 openapi 生成源目录双排除（生成源反查不在手写根，双保险） */
    private fun importOptions(): List<ImportOption> =
        listOf(
            ImportOption.DoNotIncludeTests(),
            ImportOption { location -> !location.contains("/build/generated/") },
        )

    /** 类 → 手写主源文件（包路径/源文件名反查手写根；openapi 生成源与测试类不在根内即返回 null） */
    private fun resolveMainSource(
        clazz: JavaClass,
        sourceIndex: Map<String, Path>,
    ): Path? =
        clazz.source
            .flatMap { it.fileName }
            .orElse(null)
            ?.let { sourceIndex[clazz.packageName.replace('.', '/') + "/" + it] }

    /** 手写主源码根索引：modules 各域 + kortex-app 的 src/main/kotlin 全量 .kt，按「包路径/文件名」索引 */
    private fun indexMainSources(repoRoot: Path): Map<String, Path> {
        val modulesDir = repoRoot.resolve("modules")
        val roots =
            Files.list(modulesDir).use { stream ->
                stream
                    .filter { Files.isDirectory(it) }
                    .map { it.resolve(MAIN_SOURCE_DIR) }
                    .filter { Files.exists(it) }
                    .sorted()
                    .toList()
            } +
                listOfNotNull(
                    repoRoot.resolve("kortex-app").resolve(MAIN_SOURCE_DIR).takeIf { Files.exists(it) },
                )
        val index = mutableMapOf<String, Path>()
        for (root in roots) {
            Files.walk(root).use { stream ->
                stream
                    .filter { Files.isRegularFile(it) }
                    .filter { it.toString().endsWith(".kt") }
                    .forEach { index[root.relativize(it).toString()] = it }
            }
        }
        return index
    }

    companion object {
        /** 包基：全仓生产类共享包根（app 装配 + 全部域模块） */
        private const val PACKAGE_BASE = "dev.yidafu.kortex"

        /** 手写主源码目录（相对模块根；生成物与测试源集天然不在此面） */
        private const val MAIN_SOURCE_DIR = "src/main/kotlin"

        /**
         * 单文件行数预算（物理行，含注释与空行）。取值口径：全仓 510 个手写主源文件中 503 个在
         * 500 行以内（2026-12-06 扫描），预算钉在长尾断点处；新文件一律须达预算，存量例外见 [VETERANS]。
         */
        private const val LINE_BUDGET = 500

        /** 覆盖面健全性下限：全仓手写主源文件 510 个（2026-12-06 扫描口径），解析量级跌破即检查链失效 */
        private const val MIN_COVERED_FILES = 460

        /**
         * 存量超大文件棘轮清单（key = 仓库相对路径，value = 拆分方向）。拆分落地后条目即要求移除；
         * 新增例外 = 临时豁免须随变更评审写明理由，不允许无账例外。
         */
        private val VETERANS: Map<String, String> =
            mapOf(
                "modules/kortex-runtime/src/main/kotlin/dev/yidafu/kortex/runtime/formdata/web/FormDataController.kt" to
                    "端点层 + wire 映射杂糅（30 端点 + 25 映射器）——映射族出 mapper 文件（提交载荷/文档聚合/草稿/数据查询四组）",
                "kortex-app/src/main/kotlin/dev/yidafu/kortex/assembly/flow/FlowWiring.kt" to
                    "流程域装配单文件（@Bean 群 + 6 桥接适配器类混装）——桥接适配器类出独立文件，wiring 按 kernel/任务/调度分组",
                "modules/kortex-runtime/src/main/kotlin/dev/yidafu/kortex/runtime/formdata/core/workorder/GateService.kt" to
                    "闸生命周期全承载（三开面/结论驱动/撤弃/事件/视图）——结论驱动面（driveConcludedCommand/conclude）与开面（open*）分离",
                "modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/infra/ExposedExecutionStore.kt" to
                    "四实体族 row 映射 + insert/casUpdate + hi 历史混装——row mapper 与 hi 历史读写出文件",
                "modules/kortex-runtime/src/main/kotlin/dev/yidafu/kortex/runtime/formdata/core/workorder/WorkOrderCommandService.kt" to
                    "命令面 + SLA 接线 + 幂等胶水——幂等胶水抽共用收口件（与 DocumentSubmitService 重复簇同源）",
                "modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskController.kt" to
                    "端点 + instance/timeline/job wire 映射——映射族出 mapper 文件",
                "modules/kortex-design/src/main/kotlin/dev/yidafu/kortex/design/modeling/table/domain/repository/TableRepositories.kt" to
                    "表结构域多 repository 同文件——逐仓出文件（机械拆分）",
            )
    }
}
