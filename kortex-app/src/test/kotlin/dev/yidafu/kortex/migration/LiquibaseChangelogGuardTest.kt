package dev.yidafu.kortex.migration

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path
import org.yaml.snakeyaml.Yaml

/*
 * 迁移链登记守卫（2026-12-11 Liquibase 切换批；纯 JVM，无容器无 Spring）。
 *
 * 为什么必须有它：旧自建 runner 的保护力来自「整目录扫描」——把 .sql 放进 migrations/ 就必然被应用，
 * 忘放才会漏。换 Liquibase 后执行面 = changelog 显式登记（不用 includeAll，因为它按字典序排，
 * `V10 < V2` 是本仓实证踩过的坑），于是多出一个旧机制不存在的失败模式：**脚本落盘但没登记**，
 * 空库静默少建表、旧库静默少一列，直到运行期才炸。本守卫把这条缝在编译期钉死。
 *
 * 七条断言各对应一条会静默发生的事故：漏登记 / 重复登记、id 与脚本错位（历史表记账与文件对不上）、
 * 登记序退化成字典序（V10 建的对象被 V2 依赖）、种子门控漂移（dev 数据进生产 / 生产库缺演示主体）、
 * 三条语义锚属性被改（拆语句截断 `DO $$` 块、中文 COMMENT ON 编码漂移、fat jar 内路径解析失败）、
 * 脚本里混进 `?` 算子（prepared statement 把它当参数占位符 ⇒ 该脚本每次启动必炸，V901 实测踩过）、
 * 旧库基线漂回正式链或字面量与钩子分家（归一失效 = 已迁移库首条 DDL 即 relation already exists）。
 */
class LiquibaseChangelogGuardTest : FunSpec() {
    init {
        isolationMode = IsolationMode.InstancePerTest

        test("磁盘 migrations/*.sql 与 changelog 登记集合全等（漏登记 / 重复登记即红）") {
            val disk = sqlFilesOnDisk()
            val registered = registrations().map { it.path }

            // 顺序无关的全等比较：多一个（幽灵登记）与少一个（忘登记）都红，重复登记同样红
            registered shouldContainExactlyInAnyOrder disk
            registered.size shouldBe registered.distinct().size

            // 空目录不是绿灯：链上必须有脚本，且 migrations 目录读不到即红（路径漂移自检）
            (disk.isNotEmpty() shouldBe true)
        }

        test("changeSet id = 脚本版本令牌，登记序 = 版本数值升序（不是文件名字典序）") {
            val regs = registrations()

            val mismatched =
                regs
                    .filter { it.path.substringBefore("__") != it.id }
                    .map { "  id=${it.id} 登记的是 ${it.path}（版本令牌应为 ${it.path.substringBefore("__")}）" }
                    .sorted()
            mismatched shouldBe emptyList()

            val ids = regs.map { it.id }
            ids.size shouldBe ids.distinct().size

            // 数值序：V2 必须排在 V10 之前（旧 runner 用字典序踩过，Liquibase 靠显式登记序保序）
            val numeric = ids.map { versionOf(it) }
            numeric shouldBe numeric.sorted()

            // 号段不变式：Kortex 段 < UWOC 段 < dev 种子段（跨段插号即红，段界见 ER 文档 §7.1）
            (numeric.count { it in 1..199 } shouldBe 10)
            numeric.filter { it in 200..899 }.forEach { (it >= 200) shouldBe true }
            numeric.filter { it >= 900 }.forEach { (it >= 900) shouldBe true }
            (numeric.last() >= 900) shouldBe true
        }

        test("dev_seed_ 脚本 ⇔ context: dev-seed 双向一致（种子门控不靠文件名之外的默契）") {
            val regs = registrations()

            val seedMarked = regs.filter { it.path.contains(DEV_SEED_MARKER) }.map { it.id }.sorted()
            val contextMarked = regs.filter { it.context == SEED_CONTEXT }.map { it.id }.sorted()
            val uncontextualised =
                regs
                    .filter { it.path.contains(DEV_SEED_MARKER) && it.context != SEED_CONTEXT }
                    .map { "  ${it.path} 缺 context: $SEED_CONTEXT（门控失效 = 演示数据进生产）" } +
                    regs
                        .filter { !it.path.contains(DEV_SEED_MARKER) && it.context != null }
                        .map { "  ${it.path} 带 context=${it.context}（平台 DDL 被门控 = 空库缺表）" }
                        .sorted()

            seedMarked shouldContainExactly contextMarked
            uncontextualised shouldBe emptyList()
        }

        test("三条语义锚属性逐条在场（拆语句 / 编码 / 相对路径一条都不能少）") {
            val violations =
                registrations()
                    .flatMap { reg ->
                        buildList {
                            if (!reg.relativeToChangelogFile) {
                                add("  ${reg.path} relativeToChangelogFile 非 true（兄弟文件引用，fat jar 内零 .. 歧义）")
                            }
                            if (reg.splitStatements) {
                                add("  ${reg.path} splitStatements 非 false（拆语句会截断 DO \$\$ 块）")
                            }
                            if (reg.encoding != UTF8) {
                                add("  ${reg.path} encoding 非 $UTF8（COMMENT ON 中文注释是落库数据）")
                            }
                            if (reg.author != AUTHOR) {
                                add("  ${reg.path} author 非 $AUTHOR（基线 SQL 与历史表记账按此作者匹配）")
                            }
                        }
                    }.sorted()

            violations shouldBe emptyList()
        }

        test("迁移脚本代码位置禁用 ? 算子（JDBC 把它当参数占位符，prepared statement 必失败）") {
            val offenders =
                sqlFilesOnDisk()
                    .flatMap { name ->
                        codeQuestionMarks(Files.readString(migrationsDir().resolve(name)))
                            .map { (line, text) -> "  $name:$line  $text" }
                    }.sorted()

            offenders shouldBe emptyList()
        }

        test("旧库基线只活在独立 changelog 里，且与正式链 / 钩子的字面量同源") {
            // 正式链里不许出现基线 changeset：Liquibase 开跑时把历史表快照一次性读入内存，趟内新写入的
            // 行对同一趟不可见 ⇒ 放链首 = 已迁移库照样从 V1 重放（LiquibaseMigrationIT 旧库用例实测）
            val masterPath = logicalFilePath()
            masterPath shouldBe "migrations/$MASTER_FILE"
            rawChangeSets()
                .mapNotNull { it["id"] as? String }
                .filter { it.startsWith(BASELINE_ID_PREFIX) } shouldBe emptyList()

            // 趟外跑基线的钩子 = 唯一接线点，两份字面量（旧表名 / 基线 changelog）与它同源
            val hook = hookSource()
            listOf(BASELINE_FILE, LEGACY_TABLE).filterNot { hook.contains(it) } shouldBe emptyList()

            val baselineFile = migrationsDir().resolve(BASELINE_FILE)
            Files.isReadable(baselineFile) shouldBe true
            val baselineSets = rawChangeSets(BASELINE_FILE)
            baselineSets.size shouldBe 1
            val baseline = baselineSets.single()
            (baseline["id"] as? String) shouldBe BASELINE_ID
            (baseline["author"] as? String) shouldBe AUTHOR
            logicalFilePath(BASELINE_FILE) shouldBe "migrations/$BASELINE_FILE"

            // MARK_RAN（不是 HALT）：新库上没有旧历史表是常态不是错误；钩子本身也先查表才跑，双保险
            val preConditions = asMapList(baseline["preConditions"])
            val handlers = preConditions.flatMap { it.entries }.map { "${it.key}=${it.value}" }
            (handlers.contains("onFail=MARK_RAN") shouldBe true)
            (preConditions.any { asMap(it["tableExists"])?.get("tableName") == LEGACY_TABLE } shouldBe true)

            // 归一行必须记到**正式链**名下（filename 写成本文件 = 16 段脚本全被判未应用 ⇒ 重放撞墙）；
            // 种子段的 contexts 打点同样在这段 SQL 里：V900 非幂等（显式 id 直插），漏打 = 被当未应用
            // 重放 ⇒ 撞主键
            val sql = inlineSql(baseline)
            listOf("'$masterPath'", HISTORY_TABLE, "'$SEED_CONTEXT'").filterNot { sql.contains(it) } shouldBe emptyList()
        }
    }

    // ── 解析面 ────────────────────────────────────────────────────────────────────────────────────

    /** changelog 里登记了 sqlFile 的 changeset（基线 changeset 用内联 sql，天然不入此面） */
    private fun registrations(): List<Registration> =
        rawChangeSets().mapNotNull { cs ->
            val sqlFile =
                asMapList(cs["changes"])
                    .mapNotNull { change -> asMap(change["sqlFile"]) }
                    .singleOrNull()
                    ?: return@mapNotNull null
            Registration(
                id = cs["id"] as String,
                author = cs["author"] as String,
                context = cs["context"] as String?,
                path = sqlFile["path"] as String,
                relativeToChangelogFile = sqlFile["relativeToChangelogFile"] as Boolean,
                splitStatements = sqlFile["splitStatements"] as Boolean,
                encoding = sqlFile["encoding"] as String?,
            )
        }

    /** 按登记序返回全部 changeset 原始节点 */
    private fun rawChangeSets(file: String = MASTER_FILE): List<Map<String, Any?>> =
        changelogEntries(file).mapNotNull { entry -> asMap(entry["changeSet"]) }

    private fun logicalFilePath(file: String = MASTER_FILE): String? =
        changelogEntries(file)
            .firstOrNull { it.containsKey("logicalFilePath") }
            ?.get("logicalFilePath") as String?

    private fun changelogEntries(file: String = MASTER_FILE): List<Map<String, Any?>> {
        val text = Files.readString(migrationsDir().resolve(file))
        val root = asMap(Yaml().load<Any?>(text)) ?: error("$file 解析为空")
        return asMapList(root["databaseChangeLog"]).ifEmpty { error("$file 缺 databaseChangeLog 根节点") }
    }

    /** snakeyaml 产物无类型信息：收窄集中在这两处，调用点不留 cast */
    @Suppress("UNCHECKED_CAST")
    private fun asMap(node: Any?): Map<String, Any?>? = node as? Map<String, Any?>

    private fun asMapList(node: Any?): List<Map<String, Any?>> = (node as? List<*>).orEmpty().mapNotNull { asMap(it) }

    private fun migrationsDir(): Path {
        val dir = repoRoot().resolve("kortex-app/src/main/resources/migrations")
        return dir.takeIf { Files.isDirectory(it) } ?: error("迁移目录不可读：$dir（源码树路径漂移？）")
    }

    private fun repoRoot(): Path =
        System
            .getProperty("kortex.repo.root")
            ?.let { Path.of(it) }
            ?: error("缺系统属性 kortex.repo.root（kortex-app build.gradle.kts tasks.test 注入仓库根）")

    /** 归一 changeset 的内联 SQL 原文（钩子与历史表名的字面量都在这一段里）；取不到即红，不静默空串 */
    private fun inlineSql(changeSet: Map<String, Any?>): String =
        asMapList(changeSet["changes"])
            .mapNotNull { change -> change["sql"] as? String }
            .joinToString("\n")
            .takeIf { it.isNotBlank() }
            ?: error("归一 changeset 里没有内联 sql 段（changes 形状变了？）")

    /** 跑基线的那段装配代码本体——字面量同源断言要读源码，不靠约定 */
    private fun hookSource(): String {
        val file = repoRoot().resolve(HOOK_PACKAGE_DIR).resolve(HOOK_FILE)
        return Files.readString(file.takeIf { Files.isReadable(it) } ?: error("基线钩子源码不可读：$file"))
    }

    /**
     * 扫出**代码位置**上的 `?`（跳过 `--` 行注释、块注释、`'…'` 字面量与 `$tag$…$tag$` 引用体）。
     *
     * 为什么禁：JDBC 驱动把 `?` 当参数占位符（发往服务端前改写为 `$1`），Liquibase 的执行器是
     * prepared statement ⇒ 含裸 `?` 的语句必失败（`未设定参数值 1` / `syntax error at or near "$1"`）；
     * 旧 runner 走 plain Statement 原文直发，所以 jsonb `?` 算子在旧通道侥幸可用——切换后不再侥幸。
     * jsonb 判键一律写 `jsonb_exists(x, 'k')`（`?` 就是它的运算符写法，语义逐字相同）。
     */
    private fun codeQuestionMarks(sql: String): List<Pair<Int, String>> {
        val lines = sql.lines()
        val hits = mutableListOf<Pair<Int, String>>()
        var line = 1
        var index = 0
        while (index < sql.length) {
            val ch = sql[index]
            when {
                ch == '\n' -> {
                    line++
                    index++
                }
                // 行注释：跳到行尾（注释里的 ? 无害）
                ch == '-' && sql.startsWith("--", index) -> index = sql.indexOf('\n', index).let { if (it < 0) sql.length else it }
                // 块注释：跳到 */
                ch == '/' && sql.startsWith("/*", index) -> {
                    val stop = sql.indexOf("*/", index + 2).let { if (it < 0) sql.length else it + 2 }
                    line += newlinesIn(sql, index, stop)
                    index = stop
                }
                // 字符串字面量：'' 是转义不是结束
                ch == '\'' -> {
                    val stop = skipQuoted(sql, index)
                    line += newlinesIn(sql, index, stop)
                    index = stop
                }
                // 美元引用体（BPMN XML 等整段负载）：整段跳过，内部的 ? 属于数据
                ch == '$' -> {
                    val tag = dollarTagAt(sql, index)
                    if (tag == null) {
                        index++
                    } else {
                        val stop = skipDollarBody(sql, tag, index)
                        line += newlinesIn(sql, index, stop)
                        index = stop
                    }
                }
                ch == '?' -> {
                    hits += line to lines.getOrElse(line - 1) { "" }.trim()
                    index++
                }
                else -> index++
            }
        }
        return hits
    }

    /** 跳过 `'…'` 字面量（`''` 是转义不是结束），返回闭引号之后的下标；未闭合 = 到文末 */
    private fun skipQuoted(
        sql: String,
        from: Int,
    ): Int {
        var cursor = from + 1
        while (cursor < sql.length) {
            when {
                sql[cursor] != '\'' -> cursor++
                cursor + 1 < sql.length && sql[cursor + 1] == '\'' -> cursor += 2
                else -> return cursor + 1
            }
        }
        return sql.length
    }

    /** 跳过 `$tag$…$tag$` 引用体，返回闭定界符之后的下标；未闭合 = 到文末 */
    private fun skipDollarBody(
        sql: String,
        tag: String,
        from: Int,
    ): Int = sql.indexOf(tag, from + tag.length).let { if (it < 0) sql.length else it + tag.length }

    /** `at` 处是否是美元引用定界符（`$$` 或 `$tag$`）；是则返回含两端 `$` 的标记，否则 null */
    private fun dollarTagAt(
        sql: String,
        at: Int,
    ): String? {
        var cursor = at + 1
        while (cursor < sql.length && (sql[cursor] == '_' || sql[cursor].isLetterOrDigit())) {
            cursor++
        }
        return if (cursor < sql.length && sql[cursor] == '$') sql.substring(at, cursor + 1) else null
    }

    private fun newlinesIn(
        sql: String,
        from: Int,
        to: Int,
    ): Int = sql.substring(from, to).count { it == '\n' }

    private fun sqlFilesOnDisk(): List<String> =
        Files.list(migrationsDir()).use { stream ->
            stream
                .filter { Files.isRegularFile(it) && it.toString().endsWith(".sql") }
                .map { it.fileName.toString() }
                .sorted()
                .toList()
        }

    /** `V12` → 12（版本令牌 → 数值；非数字即红，杜绝 `V1a__x.sql` 混进链） */
    private fun versionOf(token: String): Int = token.removePrefix("V").toIntOrNull() ?: error("changeset id「$token」不是 V<数字> 版本令牌")

    private data class Registration(
        val id: String,
        val author: String,
        val context: String?,
        val path: String,
        val relativeToChangelogFile: Boolean,
        val splitStatements: Boolean,
        val encoding: String?,
    )

    companion object {
        private const val MASTER_FILE = "db.changelog-master.yaml"

        /** 旧库归一专用 changelog（正式链之外，由 Boot update 前钩子跑；见那个文件的头注） */
        private const val BASELINE_FILE = "db.changelog-legacy-baseline.yaml"
        private const val BASELINE_ID = "baseline-legacy-kx-migration-history"

        /** 跑基线的装配代码（字面量同源断言读它的源码） */
        private const val HOOK_PACKAGE_DIR = "kortex-app/src/main/kotlin/dev/yidafu/kortex/assembly/migration"
        private const val HOOK_FILE = "LiquibaseLegacyHistoryConfiguration.kt"

        /** 旧薄 runner 的历史表（基线的前置条件 + 钩子的探测目标） */
        private const val LEGACY_TABLE = "kx_migration_history"

        /** Liquibase 历史表 = application.yaml 的 spring.liquibase.database-change-log-table */
        private const val HISTORY_TABLE = "kx_database_changelog"

        private const val AUTHOR = "kortex"
        private const val UTF8 = "UTF-8"
        private const val DEV_SEED_MARKER = "dev_seed_"
        private const val SEED_CONTEXT = "dev-seed"
        private const val BASELINE_ID_PREFIX = "baseline-"
    }
}
