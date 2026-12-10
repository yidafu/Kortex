package dev.yidafu.kortex.arch

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import dev.yidafu.kortex.arch.SourceFileLineBudgetTest.Companion.VETERANS
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path

/**
 * 生产主源码单文件行数预算门禁（2026-12-06，ArchUnit JVM；前端 ArchUnitTS 同款口径落 Kotlin 侧）。
 *
 * 检查面 = modules 各域与 kortex-app 的 src/main/kotlin 全量手写 Kotlin 文件（物理行含注释与空行）。
 * 实现口径：ArchUnit 从 kortex-app 测试类路径按 [PACKAGE_BASES] 逐包基导入全仓生产类（app implementation
 * 汇入全部核心域模块；本仓未引入 UWOC 业务层模块），
 * 经「包路径/源文件名」反查手写主源码树定位物理文件——openapi 生成源与测试类不在手写根内，天然出面。
 *
 * 与 detekt 的分工：detekt `LargeClass`/`TooManyFunctions` 显式关闭（高内聚大形态行数本身不构成
 * 坏味道信号，detekt.yml 有注）；本门禁不判内聚、只防「文件持续膨胀」这一物理事实——超预算即红，
 * 存量例外走 [VETERANS] 棘轮清单逐条写拆分理由，拆分落地条目即退役（Kover 棘轮同款纪律）。
 */
class SourceFileLineBudgetTest : FunSpec() {
    init {
        isolationMode = IsolationMode.InstancePerTest

        test("生产 Kotlin 主源文件行数不超预算") {
            val repoRootStr =
                System.getProperty("kortex.repo.root")
                    ?: error("缺系统属性 kortex.repo.root（kortex-app build.gradle.kts tasks.test 注入仓库根）")
            val repoRoot = Path.of(repoRootStr)
            val sourceIndex = indexMainSources(repoRoot)
            // 逐包基各自导入再并成 JavaClass 序列（JavaClasses 无跨基合并算子；文件级去重在下文按仓库相对路径收口）
            val classes: List<JavaClass> = PACKAGE_BASES.flatMap { base -> ClassFileImporter(importOptions()).importPackages(base) }

            val linesByRepoRel = mutableMapOf<String, Int>()
            for (clazz in classes) {
                val file = resolveMainSource(clazz, sourceIndex) ?: continue
                val repoRel = toRelPosixPath(repoRoot.relativize(file))
                if (linesByRepoRel.containsKey(repoRel)) continue // 一文件多顶层类去重
                linesByRepoRel[repoRel] = Files.readAllLines(file).size
            }

            // 健全性底线：解析进检查面的手写主源文件数须达全仓量级——类路径/包结构漂移导致的静默空转在此显式变红
            (linesByRepoRel.size >= MIN_COVERED_FILES).shouldBe(
                true,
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

            (violations.isEmpty() && retired.isEmpty()).shouldBe(
                true,
                buildString {
                    appendLine("主源码单文件行数门禁失败（预算 $LINE_BUDGET 行；存量例外 ${VETERANS.size} 项，退役待处理 ${retired.size} 项）：")
                    violations.forEach(::appendLine)
                    retired.forEach(::appendLine)
                },
            )
        }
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
                    .forEach { index[toRelPosixPath(root.relativize(it))] = it }
            }
        }
        return index
    }

    /**
     * 相对路径 → POSIX 分隔符键。
     *
     * 索引键与反查键（[resolveMainSource] 的包路径 / [VETERANS] 的仓库相对路径）都是 `/` 分隔，
     * 而 Windows 上 `Path.toString()` 给反斜杠——不统一则索引永不命中，门禁只解析到 0 个文件
     * （2026-12-07 Windows 实证），故两侧键一律先归一。
     */
    private fun toRelPosixPath(path: Path): String = path.joinToString("/") { it.toString() }

    companion object {
        /**
         * 包基：全仓生产类共享包根（app 装配 + 全部核心域模块）。源码根索引逐模块遍历 modules 目录，
         * 本仓未引入 UWOC 业务层模块，故包基只有 Kortex 核心根。
         */
        private val PACKAGE_BASES: Array<String> = arrayOf("dev.yidafu.kortex")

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
         *
         * 2026-12-06 拆分批：首批 7 例全量退役（FormDataController 865→464 / FlowWiring 652→351 /
         * GateService 640→381 / ExposedExecutionStore 606→450 / WorkOrderCommandService 557→431 /
         * FlowTaskController 539→378 / TableRepositories 523→六文件）——清单清零，门禁进入无例外态。
         * 同日 T1 服务任务批（并行在制品）使 BpmnParser 482→569 入账：解析器按节点族分文件挂账流程域批。
         */
        private val VETERANS: Map<String, String> =
            mapOf(
                "modules/kortex-flow-compiler/src/main/kotlin/dev/yidafu/kortex/flow/compiler/BpmnParser.kt" to
                    "解析器单文件全节点族（T1 服务任务批增至 569）——parse* 按节点族出文件（挂账流程域收口批，避免与在制品冲突）",
            )
    }
}
