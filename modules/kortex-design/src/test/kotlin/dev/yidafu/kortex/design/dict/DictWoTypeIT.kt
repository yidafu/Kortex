package dev.yidafu.kortex.design.dict

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.design.dict.core.DictAdminService
import dev.yidafu.kortex.design.dict.core.DictBatchQueryCmd
import dev.yidafu.kortex.design.dict.core.DictErrorCodes
import dev.yidafu.kortex.design.dict.core.DictItemCreateCmd
import dev.yidafu.kortex.design.dict.core.DictItemNodeDto
import dev.yidafu.kortex.design.dict.core.DictItemUpdateCmd
import dev.yidafu.kortex.design.dict.core.DictQueryService
import dev.yidafu.kortex.design.dict.core.DictTypeCreateCmd
import dev.yidafu.kortex.design.dict.core.DictTypeUpdateCmd
import dev.yidafu.kortex.design.dict.core.FormDictReferenceProbe
import dev.yidafu.kortex.design.dict.domain.repository.DictItemRepository
import dev.yidafu.kortex.design.dict.domain.repository.DictTypeRepository
import dev.yidafu.kortex.design.dict.domain.table.DictStatus
import dev.yidafu.kortex.design.dict.domain.table.DictStructure
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefTable
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldTable
import dev.yidafu.kortex.design.wotype.core.WoTypeAdminService
import dev.yidafu.kortex.design.wotype.core.WoTypeAggregateService
import dev.yidafu.kortex.design.wotype.core.WoTypeCreateCmd
import dev.yidafu.kortex.design.wotype.core.WoTypeErrorCodes
import dev.yidafu.kortex.design.wotype.core.WoTypeNodeDto
import dev.yidafu.kortex.design.wotype.core.WoTypeQueryService
import dev.yidafu.kortex.design.wotype.core.WoTypeUpdateCmd
import dev.yidafu.kortex.design.wotype.domain.repository.WoTypeRepository
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeSource
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * dict + wotype 子域 IT（C1 收口验证面——Testcontainers 真 PG，V1+V2+V5 迁移真身建表）：
 * 类型生命周期（键形态/唯一/structure 不可改/CAS/停用引用清单）→ 项 CRUD（FLAT 拒父/树深/移动防环）
 * → 聚合四查法（flat/tree/children/batch）→ 工单类型（AABBCC/前缀/唯一三族/树三模式/级联停用/R10 绑定表单）。
 */

@SpringBootTest(classes = [DictWoTypeIT.Cfg::class])
class DictWoTypeIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        @BeforeAll
        @JvmStatic
        fun startContainer() {
            pg.start()
        }
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        DictTypeRepository::class,
        DictItemRepository::class,
        DictAdminService::class,
        DictQueryService::class,
        FormDictReferenceProbe::class,
        FormFieldRepository::class,
        FormDefRepository::class,
        WoTypeRepository::class,
        WoTypeQueryService::class,
        WoTypeAdminService::class,
        WoTypeAggregateService::class,
    )
    class Cfg {
        @Bean
        fun dataSource(): DataSource =
            PGSimpleDataSource().apply {
                setURL(pg.jdbcUrl)
                user = pg.username
                password = pg.password
            }

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { createAll() }
    }

    /** 建表 = 执行 V1+V2+V5 迁移 SQL 真身（form 侧表供引用/绑定面） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                listOf(
                    "V1__design_modeling_table.sql",
                    "V2__design_modeling_form.sql",
                    "V4__runtime_work_order.sql",
                    "V5__design_dict_wotype.sql",
                    "V29__design_work_order_dispatch.sql",
                ).joinToString("\n") {
                    SchemaBoot::class.java.classLoader
                        .getResource(it)!!
                        .readText()
                }
            val statements =
                sql
                    .lineSequence()
                    .filterNot { it.trimStart().startsWith("--") }
                    .joinToString("\n")
                    .split(";")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            ds.connection.use { conn ->
                conn.autoCommit = true
                conn.createStatement().use { stmt -> statements.forEach { stmt.execute(it) } }
            }
        }
    }

    @Autowired
    private lateinit var dictAdmin: DictAdminService

    @Autowired
    private lateinit var dictQuery: DictQueryService

    @Autowired
    private lateinit var woAdmin: WoTypeAdminService

    @Autowired
    private lateinit var woAggregate: WoTypeAggregateService

    @Autowired
    private lateinit var woQuery: WoTypeQueryService

    @Autowired
    private lateinit var tx: TransactionTemplate

    // ------------------------------------------------------------------ 字典类型

    @Test
    fun `字典类型生命周期 键形态 唯一 structure 不可改 CAS 停用引用`() {
        // 键形态：非 kebab-case 拒——按生产现状钉（键形态拒复用 42231），码义待裁定
        assertFailsWith<KortexException> {
            dictAdmin.createType(DictTypeCreateCmd("BadKey", "坏键", DictStructure.FLAT, null), "t")
        }.let { assertEquals(DictErrorCodes.DICT_PARENT_MISMATCH.code, it.errorCode.code) }
        val type = dictAdmin.createType(DictTypeCreateCmd("it-dict-a", "字典A", DictStructure.TREE, "描述"), "t")
        assertEquals(DictStructure.TREE, type.structure)
        // 唯一
        assertFailsWith<KortexException> {
            dictAdmin.createType(DictTypeCreateCmd("it-dict-a", "重复", DictStructure.FLAT, null), "t")
        }.let { assertEquals(ErrorCodes.STATE_CONFLICT.code, it.errorCode.code) }
        // 读面 + 分页过滤
        assertEquals("字典A", dictAdmin.getType("it-dict-a").name)
        dictAdmin.createType(DictTypeCreateCmd("it-dict-b", "字典B", DictStructure.FLAT, null), "t")
        // keyword 命中自有二键：精确键集合 + 同条件 total（keyword = dict_key LIKE OR name LIKE）
        val keyedTypes = dictAdmin.listTypes(1, 10, null, null, "it-dict")
        assertEquals(listOf("it-dict-a", "it-dict-b"), keyedTypes.first.map { it.dictKey }.sorted())
        assertEquals(2L, keyedTypes.second)
        // ENABLED×FLAT 组合过滤（keyword=null 全量臂）：TREE 的 it-dict-a 被结构过滤排除
        val enabledFlat = dictAdmin.listTypes(1, 10, DictStatus.ENABLED, DictStructure.FLAT, null)
        val enabledFlatKeys = enabledFlat.first.map { it.dictKey }.filter { it.startsWith("it-dict-") }
        assertEquals(listOf("it-dict-b"), enabledFlatKeys)
        // 同组合 + keyword 收敛自有族：total = 同条件 count，可精确钉
        val enabledFlatScoped = dictAdmin.listTypes(1, 10, DictStatus.ENABLED, DictStructure.FLAT, "it-dict")
        assertEquals(listOf("it-dict-b"), enabledFlatScoped.first.map { it.dictKey })
        assertEquals(1L, enabledFlatScoped.second)
        assertTrue(dictAdmin.listTypes(1, 10, null, DictStructure.TREE, "字典A").second == 1L)
        // structure 不可改 42230 / 编辑成功 / CAS 冲突
        assertFailsWith<KortexException> {
            dictAdmin.updateType("it-dict-a", DictTypeUpdateCmd(null, null, DictStructure.FLAT, type.versionNo), "t")
        }.let { assertEquals(DictErrorCodes.DICT_STRUCTURE_IMMUTABLE.code, it.errorCode.code) }
        val updated = dictAdmin.updateType("it-dict-a", DictTypeUpdateCmd("字典A改", "新描述", DictStructure.TREE, type.versionNo), "t")
        assertEquals("字典A改", updated.name)
        assertFailsWith<KortexException> {
            dictAdmin.updateType("it-dict-a", DictTypeUpdateCmd("再改", null, null, type.versionNo), "t")
        }.let { assertEquals(ErrorCodes.VERSION_CONFLICT.code, it.errorCode.code) }
        // 缺失面
        assertFailsWith<KortexException> { dictAdmin.getType("no-such-dict") }
            .let { assertEquals(DictErrorCodes.DICT_TYPE_NOT_FOUND.code, it.errorCode.code) }
        // 停用：引用清单（kx_form_field.dict_key 聚合）提示不阻断
        seedFormField("it-form-d", "f1", "it-dict-a")
        val (disabled, references) = dictAdmin.changeTypeStatus("it-dict-a", DictStatus.DISABLED, updated.versionNo, "t")
        assertEquals(DictStatus.DISABLED, disabled.status)
        assertEquals(listOf("it-form-d" to "f1"), references)
        // 启用面（引用清单恒空）
        val (enabled, emptyRefs) = dictAdmin.changeTypeStatus("it-dict-a", DictStatus.ENABLED, disabled.versionNo, "t")
        assertEquals(DictStatus.ENABLED, enabled.status)
        assertTrue(emptyRefs.isEmpty())
        assertFailsWith<KortexException> {
            dictAdmin.changeTypeStatus("it-dict-a", DictStatus.DISABLED, disabled.versionNo, "t")
        }.let { assertEquals(ErrorCodes.VERSION_CONFLICT.code, it.errorCode.code) }
    }

    // ------------------------------------------------------------------ 字典项

    @Test
    fun `字典项 CRUD FLAT 拒父 树深防环 移动`() {
        dictAdmin.createType(DictTypeCreateCmd("it-flat", "平字典", DictStructure.FLAT, null), "t")
        dictAdmin.createType(DictTypeCreateCmd("it-tree", "树字典", DictStructure.TREE, null), "t")
        // FLAT 挂父 42231 / FLAT 移动 42231
        assertFailsWith<KortexException> {
            dictAdmin.createItem("it-flat", DictItemCreateCmd("f1", "项1", "f0", 1, null), "t")
        }.let { assertEquals(DictErrorCodes.DICT_PARENT_MISMATCH.code, it.errorCode.code) }
        val blankRoot = dictAdmin.createItem("it-flat", DictItemCreateCmd("f0", "空串父", "", 1, null), "t")
        assertEquals("", blankRoot.parentCode) // FLAT 空串 = 根哨兵合法（isNullOrBlank 空串臂）
        val flatItem = dictAdmin.createItem("it-flat", DictItemCreateCmd("f1", "项1", null, 1, buildJsonObject { put("k", "v") }), "t")
        assertEquals("", flatItem.parentCode)
        assertEquals(0, dictAdmin.createItem("it-flat", DictItemCreateCmd("f2", "缺省排序", null, null, null), "t").sortNo) // ?: 0 缺省臂
        assertFailsWith<KortexException> { dictAdmin.moveItem("it-flat", "f1", "f0", flatItem.versionNo, "t") }
            .let { assertEquals(DictErrorCodes.DICT_PARENT_MISMATCH.code, it.errorCode.code) }
        // 父不存在 42231 / 项重复 / 项编辑 CAS
        assertFailsWith<KortexException> {
            dictAdmin.createItem("it-tree", DictItemCreateCmd("t1", "节点", "no-parent", 1, null), "t")
        }.let { assertEquals(DictErrorCodes.DICT_PARENT_MISMATCH.code, it.errorCode.code) }
        // sortNo 显式传值 + TREE 空串 parentCode（blank = 根哨兵）+ 正则常量读面
        val sorted = dictAdmin.createItem("it-tree", DictItemCreateCmd("t0", "显式排序", "", 9, null), "t")
        assertEquals(9, sorted.sortNo)
        // 正则常量读面（^[a-z][a-z0-9]*(-[a-z0-9]+)*$）：首字符非小写字母 / 连续或尾随连字符均拒
        assertTrue(DictAdminService.DICT_KEY_REGEX.matches("abc-123"))
        assertTrue(DictAdminService.DICT_KEY_REGEX.matches("a"))
        assertTrue(DictAdminService.DICT_KEY_REGEX.matches("a-b-c"))
        assertFalse(DictAdminService.DICT_KEY_REGEX.matches("1abc"))
        assertFalse(DictAdminService.DICT_KEY_REGEX.matches("-abc"))
        assertFalse(DictAdminService.DICT_KEY_REGEX.matches("a--b"))
        assertFalse(DictAdminService.DICT_KEY_REGEX.matches("ab-"))
        val root = dictAdmin.createItem("it-tree", DictItemCreateCmd("t1", "根", null, 1, null), "t")
        assertFailsWith<KortexException> {
            dictAdmin.createItem("it-tree", DictItemCreateCmd("t1", "重复", null, 1, null), "t")
        }.let { assertEquals(ErrorCodes.STATE_CONFLICT.code, it.errorCode.code) }
        val edited = dictAdmin.updateItem("it-tree", "t1", DictItemUpdateCmd("根改", 2, DictStatus.DISABLED, null, root.versionNo), "t")
        assertEquals("根改", edited.label)
        assertEquals(DictStatus.DISABLED, edited.status)
        dictAdmin.updateItem("it-tree", "t1", DictItemUpdateCmd(null, null, DictStatus.ENABLED, null, edited.versionNo), "t")
        assertFailsWith<KortexException> {
            dictAdmin.updateItem("it-tree", "t1", DictItemUpdateCmd(null, null, null, null, root.versionNo), "t")
        }.let { assertEquals(ErrorCodes.VERSION_CONFLICT.code, it.errorCode.code) }
        // 树深上限 42233（缺省 4：t1→t2→t3→t4 ok；t5 超）
        var parent = "t1"
        for (i in 2..4) {
            parent = dictAdmin.createItem("it-tree", DictItemCreateCmd("t$i", "层$i", parent, i, null), "t").itemCode
        }
        assertFailsWith<KortexException> {
            dictAdmin.createItem("it-tree", DictItemCreateCmd("t5", "超深", parent, 5, null), "t")
        }.let { assertEquals(DictErrorCodes.DICT_DEPTH_EXCEEDED.code, it.errorCode.code) }
        // 移动防环 42232：t1 移到自身子孙下
        assertFailsWith<KortexException> { dictAdmin.moveItem("it-tree", "t1", "t2", root.versionNo, "t") }
            .let { assertEquals(DictErrorCodes.DICT_MOVE_CYCLE.code, it.errorCode.code) }
        assertFailsWith<KortexException> { dictAdmin.moveItem("it-tree", "t1", "t1", root.versionNo, "t") }
            .let { assertEquals(DictErrorCodes.DICT_MOVE_CYCLE.code, it.errorCode.code) }
        // 子树移动成功（t2 子树挂到 t4 下——t4 是 t2 的子孙，成环拒）→ 改挂 t1 下平级重挂
        val t2 = dictAdmin.listItems("it-tree", true).first { it.itemCode == "t2" }
        assertFailsWith<KortexException> { dictAdmin.moveItem("it-tree", "t2", "t4", t2.versionNo, "t") }
            .let { assertEquals(DictErrorCodes.DICT_MOVE_CYCLE.code, it.errorCode.code) }
        val moved = dictAdmin.moveItem("it-tree", "t2", "t1", t2.versionNo, "t")
        assertEquals("t1", moved.parentCode)
        // 移到根（blank parent）+ 移动 CAS 冲突
        val reRooted = dictAdmin.moveItem("it-tree", "t2", "", moved.versionNo, "t")
        assertEquals("", reRooted.parentCode)
        assertFailsWith<KortexException> { dictAdmin.moveItem("it-tree", "t2", "t1", moved.versionNo, "t") }
            .let { assertEquals(ErrorCodes.VERSION_CONFLICT.code, it.errorCode.code) }
        // 缺失面
        assertFailsWith<KortexException> { dictAdmin.updateItem("it-tree", "ghost", DictItemUpdateCmd(null, null, null, null, 0), "t") }
            .let { assertEquals(DictErrorCodes.DICT_ITEM_NOT_FOUND.code, it.errorCode.code) }
    }

    // ------------------------------------------------------------------ 聚合四查法

    @Test
    fun `聚合四查法 flat tree children batch`() {
        dictAdmin.createType(DictTypeCreateCmd("it-agg", "聚合字典", DictStructure.TREE, null), "t")
        dictAdmin.createItem("it-agg", DictItemCreateCmd("a", "A", null, 1, null), "t")
        dictAdmin.createItem("it-agg", DictItemCreateCmd("b", "B", "a", 2, null), "t")
        dictAdmin.createItem("it-agg", DictItemCreateCmd("c", "C", "b", 3, null), "t")
        val d = dictAdmin.createItem("it-agg", DictItemCreateCmd("d", "D", null, 4, null), "t")
        dictAdmin.updateItem("it-agg", "d", DictItemUpdateCmd(null, null, DictStatus.DISABLED, null, d.versionNo), "t")
        // meta
        val (meta, maxDepth) = dictQuery.meta("it-agg")
        assertEquals(DictStructure.TREE, meta.structure)
        assertEquals(4, maxDepth)
        // flat（缺省不含停用）/ includeDisabled
        assertEquals(3, dictQuery.items("it-agg", "flat", null, false).size)
        assertEquals(4, dictQuery.items("it-agg", "flat", null, true).size)
        // tree 嵌套
        val tree = dictQuery.items("it-agg", "tree", null, false)
        assertEquals(listOf("a"), tree.map { it.code })
        assertEquals(listOf("b"), tree.single().children?.map { it.code })
        assertEquals(
            listOf("c"),
            tree
                .single()
                .children
                ?.single()
                ?.children
                ?.map { it.code },
        )
        // children 懒加载（以 parent 为根的子树，含自身）
        val children = dictQuery.items("it-agg", "children", "a", false)
        assertEquals(listOf("a"), children.map { it.code })
        assertEquals(listOf("b"), children.single().children?.map { it.code })
        assertEquals(
            listOf("c"),
            children
                .single()
                .children
                ?.single()
                ?.children
                ?.map { it.code },
        )
        // FLAT 字典 children 退化（parent 过滤；空串 = 根哨兵）
        dictAdmin.createType(DictTypeCreateCmd("it-agg-flat", "平聚合", DictStructure.FLAT, null), "t")
        dictAdmin.createItem("it-agg-flat", DictItemCreateCmd("x", "X", null, 1, null), "t")
        assertTrue(dictQuery.items("it-agg-flat", "children", "", false).map { it.code } == listOf("x"))
        // batch：未知键空数组不报错
        val batch = dictQuery.batch(DictBatchQueryCmd(listOf("it-agg", "no-such", "it-agg"), false))
        assertEquals(2, batch.size)
        assertEquals(3, batch["it-agg"]?.size)
        assertTrue(batch["no-such"].orEmpty().isEmpty())
        // 422 断言殿后（异常标记回滚位后不再续用同线程会话——方法尾防串染）
        assertFailsWith<KortexException> { dictQuery.items("it-agg", "children", null, false) }
            .let { assertEquals(ErrorCodes.VALIDATION_FAILED.code, it.errorCode.code) }
        assertFailsWith<KortexException> { dictQuery.items("it-agg", "ghost-mode", null, false) }
            .let { assertEquals(ErrorCodes.VALIDATION_FAILED.code, it.errorCode.code) }
    }

    // ------------------------------------------------------------------ 工单类型

    @Test
    fun `工单类型创建校验族 AABBCC 前缀 唯一 悬空父`() {
        fun create(
            code: String,
            name: String,
            parent: String? = null,
            prefix: String? = null,
        ) = woAdmin.create(WoTypeCreateCmd(code, name, parent, prefix, null), "t")
        // AABBCC 形态 42234
        assertFailsWith<KortexException> { create("1A0000", "坏码") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_CODE_INVALID.code, it.errorCode.code) }
        assertFailsWith<KortexException> { create("0100000", "七位") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_CODE_INVALID.code, it.errorCode.code) }
        assertFailsWith<KortexException> { create("000000", "段零") } // 00 段仅父级占位
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_CODE_INVALID.code, it.errorCode.code) }
        // 一级禁配前缀 42235 / 二级前缀必填 42235
        assertFailsWith<KortexException> { create("010000", "分类", prefix = "AB") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_PREFIX_REQUIRED.code, it.errorCode.code) }
        // 悬空父 42234
        assertFailsWith<KortexException> { create("010200", "悬空", parent = "010000", prefix = "AB") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_CODE_INVALID.code, it.errorCode.code) }
        // parentCode 与编码路径不符 42234
        create("010000", "一类")
        assertFailsWith<KortexException> { create("010100", "二类", parent = "020000", prefix = "AA") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_CODE_INVALID.code, it.errorCode.code) }
        create("010100", "二类", parent = "010000", prefix = "AA")
        // 二级缺前缀 42235 / 前缀占用 42236 / 同父同名 42236 / type_code 重复 42236
        assertFailsWith<KortexException> { create("010200", "三类无缀", parent = "010000") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_PREFIX_REQUIRED.code, it.errorCode.code) }
        assertFailsWith<KortexException> { create("010200", "三类占缀", parent = "010000", prefix = "AA") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_DUPLICATE.code, it.errorCode.code) }
        assertFailsWith<KortexException> { create("010300", "二类", parent = "010000", prefix = "BB") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_DUPLICATE.code, it.errorCode.code) }
        assertFailsWith<KortexException> { create("010100", "重复码", parent = "010000", prefix = "CC") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_DUPLICATE.code, it.errorCode.code) }
        val l3 = create("010101", "三类", parent = "010100", prefix = "AAA")
        assertEquals(3, l3.level)
        // sortNo 显式传值（?: 0 非空臂）/ 空串 parentCode（takeIf blank 跳过臂）/ 空串前缀（isNullOrBlank 空串臂）
        create("010102", "显式排序", parent = "010100", prefix = "AAB").let { assertEquals(0, it.sortNo) } // sortNo null → 0
        // blank parentCode = 未声明（takeIf isNotBlank 假臂跳路径校验），落库父级仍由编码路径推导
        val blankParentDeclared = woAdmin.create(WoTypeCreateCmd("010103", "空父参", "", "AAC", 7), "t")
        assertEquals(7, blankParentDeclared.sortNo)
        assertEquals("010100", blankParentDeclared.parentCode)
        assertEquals(3, blankParentDeclared.level)
        assertFailsWith<KortexException> { create("010104", "空前缀", parent = "010100", prefix = "") }
            .let { assertEquals(WoTypeErrorCodes.WOTYPE_PREFIX_REQUIRED.code, it.errorCode.code) }
        // get 成功读面 + 缺失面 update/changeStatus
        assertEquals("一类", woAdmin.get("010000").name)
        assertFailsWith<KortexException> { woAdmin.update("999998", WoTypeUpdateCmd(null, null, 0), "t") }
            .let { assertEquals(FormErrorCodes.WOTYPE_NOT_FOUND.code, it.errorCode.code) }
        assertFailsWith<KortexException> { woAdmin.changeStatus("999997", WoTypeStatus.DISABLED, 0, "t") }
            .let { assertEquals(FormErrorCodes.WOTYPE_NOT_FOUND.code, it.errorCode.code) }
        // 编辑（改名/排序）+ CAS + 编码不可改面（载荷不含）
        val renamed = woAdmin.update("010101", WoTypeUpdateCmd("三类改", 5, l3.versionNo), "t")
        assertEquals("三类改", renamed.name)
        assertFailsWith<KortexException> { woAdmin.update("010101", WoTypeUpdateCmd(null, null, l3.versionNo), "t") }
            .let { assertEquals(ErrorCodes.VERSION_CONFLICT.code, it.errorCode.code) }
        assertFailsWith<KortexException> { woAdmin.get("999999") }
            .let { assertEquals(FormErrorCodes.WOTYPE_NOT_FOUND.code, it.errorCode.code) }
    }

    @Test
    fun `工单类型树三模式 级联停用 聚合面 绑定表单`() {
        fun create(
            code: String,
            name: String,
            parent: String? = null,
            prefix: String? = null,
        ) = woAdmin.create(WoTypeCreateCmd(code, name, parent, prefix, null), "t")
        create("200000", "二类目")
        val b = create("200100", "子类", parent = "200000", prefix = "BB")
        create("200101", "叶类", parent = "200100", prefix = "BBA")
        create("200102", "叶类乙", parent = "200100", prefix = "BBB")
        // LAZY：缺省一级 / 按父级（用例间共享库——过滤本族 20xxxx）
        assertEquals(listOf("200000"), woAdmin.tree("LAZY", null, null).filter { it.typeCode.startsWith("20") }.map { it.typeCode })
        assertEquals(listOf("200100"), woAdmin.tree("LAZY", "200000", null).map { it.typeCode })
        assertEquals(listOf("200101", "200102"), woAdmin.tree("LAZY", "200100", null).map { it.typeCode })
        // FULL / source 过滤（BUILTIN 空——R10 无 seed）
        assertEquals(4, woAdmin.tree("FULL", null, null).count { it.typeCode.startsWith("20") })
        assertTrue(woAdmin.tree("FULL", null, WoTypeSource.BUILTIN).isEmpty())
        // 级联停用：父停用 → ENABLED 树子树整体不可见；isLaunchable 祖先链联动
        assertTrue(woQuery.isLaunchable("200101"))
        val disabled = woAdmin.changeStatus("200100", WoTypeStatus.DISABLED, b.versionNo, "t")
        assertEquals(WoTypeStatus.DISABLED, disabled.status)
        // full 聚合树停用窗口内含 DISABLED 节点（enabled=false 臂）
        val fullWhileDisabled = woAggregate.metaTree("full").flatMap { root -> flattenWo(root) }.first { it.typeCode == "200100" }
        assertEquals(false, fullWhileDisabled.enabled)
        val enabled20 = woAdmin.tree("ENABLED", null, null).filter { it.typeCode.startsWith("20") }
        assertEquals(listOf("200000"), enabled20.map { it.typeCode }) // 停用节点子树整体不可见
        assertTrue(!woQuery.isLaunchable("200101")) // 祖先停用 → 不可发起
        woAdmin.changeStatus("200100", WoTypeStatus.ENABLED, disabled.versionNo, "t")
        assertEquals(4, woAdmin.tree("ENABLED", null, null).count { it.typeCode.startsWith("20") })
        // 启停 CAS
        assertFailsWith<KortexException> { woAdmin.changeStatus("200100", WoTypeStatus.DISABLED, disabled.versionNo, "t") }
            .let { assertEquals(ErrorCodes.VERSION_CONFLICT.code, it.errorCode.code) }
        // 聚合树：enabled 嵌套 / full 含停用
        val metaTree = woAggregate.metaTree("enabled").filter { root -> root.typeCode.startsWith("20") }
        assertEquals(listOf("200000"), metaTree.map { it.typeCode })
        val sub = metaTree.single().children.single()
        assertEquals(listOf("200101", "200102"), sub.children.map { it.typeCode })
        assertEquals(
            4,
            woAggregate
                .metaTree("full")
                .flatMap { root -> flattenWo(root) }
                .count { it.typeCode.startsWith("20") },
        ) // 全族节点（嵌套展平计数）
        // children 聚合
        assertEquals(listOf("200100"), woAggregate.children("200000").map { it.typeCode })
        // 绑定表单：类型不存在 40428 / 未绑定 null / 绑定单值
        assertFailsWith<KortexException> { woAggregate.boundForm("999999") }
            .let { assertEquals(FormErrorCodes.WOTYPE_NOT_FOUND.code, it.errorCode.code) }
        assertEquals(null, woAggregate.boundForm("200101"))
        seedFormDef("it-form-wt", "工单表单", "200101")
        val bound = woAggregate.boundForm("200101")
        assertEquals("it-form-wt", bound?.formKey)
    }

    // ------------------------------------------------------------------ 种子助手

    private fun seedFormField(
        formKey: String,
        fieldKey: String,
        dictKey: String,
    ) {
        tx.execute {
            FormFieldTable.insert { col ->
                col[FormFieldTable.formKey] = formKey
                col[FormFieldTable.fieldKey] = fieldKey
                col[label] = "字段"
                col[dataType] = "TEXT"
                col[widget] = "input"
                col[FormFieldTable.dictKey] = dictKey
                col.stampCreated(FormFieldTable, "t", OffsetDateTime.now(ZoneOffset.UTC))
            }
            Unit
        }
    }

    private fun seedFormDef(
        formKey: String,
        name: String,
        woTypeCode: String,
    ) {
        tx.execute {
            FormDefTable.insert { col ->
                col[FormDefTable.formKey] = formKey
                col[FormDefTable.name] = name
                col[status] = "DRAFT"
                col[currentVersion] = 0
                col[fieldsFinalized] = false
                col[FormDefTable.woTypeCode] = woTypeCode
                col.stampCreated(FormDefTable, "t", OffsetDateTime.now(ZoneOffset.UTC))
            }
            Unit
        }
    }

    private fun flatten(node: DictItemNodeDto): List<DictItemNodeDto> = listOf(node) + (node.children.orEmpty().flatMap { flatten(it) })

    private fun flattenWo(node: WoTypeNodeDto): List<WoTypeNodeDto> = listOf(node) + node.children.flatMap { flattenWo(it) }
}
