package dev.yidafu.kortex.dispatch.api

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 原子分派器 SPI（层①，D22；承原仓 kortex-api AtomicDispatcher 同名同语义——kotlinx 化：
 * JsonNode → JsonObject）。最基础、不可再分的「找人」单元：单向函数
 * user = fn(data, config, candidates, op)——实现只管产 S（收窄型以 candidates 为池过滤），
 * 集合代数 acc = op(acc, S) 全在管道 executeStepPipe——SPI 面零集合代数（分派域核心设计 §2.4.7）。
 * 注册 = Spring 注入 List<AtomicDispatcher> → DispatchRegistrar typeKey 归一映射（插件通道随生态引入）。
 */

/** 步骤集合语义（D47 管道）：REPLACE 替换累计集 / UNION 并入去重 / INTERSECT 收窄 */
enum class StepOp { REPLACE, UNION, INTERSECT }

/** 步骤执行门槛：ALWAYS 恒执行 / ONLY_IF_EMPTY 累计集从未非空过才执行（everPopulated 守卫） */
enum class RunIf { ALWAYS, ONLY_IF_EMPTY }

/** 分派角色（D14 执行入参：规则不绑角色，按传入角色差异化返回） */
enum class DispatchRole { HANDLER, REVIEWER, CC }

/** 投影变量数据类型（input_vars_json.data_type 封闭十值，D14） */
enum class RuleInputDataType { TEXT, NUMBER, BOOLEAN, DATE, DATETIME, DICT, REGION, COORD, PERSON, ORG }

/** 投影变量声明（input_vars_json 数组元素，D14/D22——@Serializable 供 jsonb 载体绑定） */
@kotlinx.serialization.Serializable
data class VarDecl(
    val varKey: String,
    val name: String,
    val dataType: RuleInputDataType,
    val dictKey: String? = null,
    val required: Boolean = false,
    val defaultValue: String? = null,
    val description: String? = null,
)

interface AtomicDispatcher {
    /** 注册键（小写连字符归一形；[BuiltinDispatcherKeys] 12 键） */
    val typeKey: String

    /** 产品语义标题（分派器目录页 2026-11-15——清单与详情的展示名，代码注册面声明，前端零硬编码源） */
    val title: String
        get() = typeKey

    /** 声明支持的分派角色（绑定侧校验「规则支持当前角色」） */
    val supportedRoles: Set<DispatchRole>

    /** 投影变量声明（规则 input_vars 声明与之对齐；配置留空时读投影同名变量的键面提示） */
    val inputSchema: List<VarDecl>

    /** 类型配置 schema（真自由载荷自描述；前端 configSchema 词表渲染消费，§4.2） */
    val configSchema: JsonObject

    /**
     * 声明本分派器支持的步骤集合语义（缺省生成型 REPLACE + UNION；收窄型覆写补充 INTERSECT；
     * ACTIVE 仅 INTERSECT——发布校验 42253 聚合 + 运行期 check 双拦）。
     */
    val supportedOps: Set<StepOp>
        get() = setOf(StepOp.REPLACE, StepOp.UNION)

    /**
     * 解析本步产出 S：管道按步骤 [op] 应集 acc = op(acc, S)。
     *
     * @param candidates 上一步累计集（生成型忽略；收窄型以它为池过滤）
     * @param op 本步集合语义（实现可按 [supportedOps] 校验拒执行）
     */
    fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget>
}

/**
 * 分派器执行上下文（管道逐步骤构造；[resolve] 消费的运行数据面）：
 * ruleInputs = 该规则投影变量扁平面（assembleInputs 后形态——触发直带 / 绑定映射投影），
 * kx = kx:\* 七键内置上下文，coordinate = GCJ02 归一坐标（D45），geoListKeys = 规则级地理匹配
 * 限定域（REGION_MAPPING/GRID 步骤并入步骤配置，D22）。notes/matchedRegion 为留痕收集面
 * （GRID 命中注记与 matched_region_key 决策行锚，§2.4.8⑥）。
 */
class DispatchStepContext(
    val role: DispatchRole,
    val ruleInputs: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
    val variables: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
    val kx: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
    val coordinate: GeoPoint? = null,
    val geoListKeys: List<String> = emptyList(),
) {
    val notes: MutableList<String> = mutableListOf()

    /** 地理命中区域键（GRID 记录——matched_region_key 决策行锚 + poolKey 派生锚，§2.4.8⑦） */
    var matchedRegionKey: String? = null

    /** 命中 GRID 步骤的 mode（poolKey 派生分支，进程内携带不落列） */
    var gridMode: String? = null

    fun note(text: String) {
        notes += text
    }
}

/** 分派目标 = 人 + 决策理由（D14 统一有序用户列表元素；出参恒 username，D23） */
data class ScoredTarget(
    val username: String,
    val score: Double? = null,
    val reason: String? = null,
)

/** 坐标（GCJ02 归一后；D45——归一在触发组装步 0 完成，本域不做坐标系换算） */
data class GeoPoint(
    val lon: Double,
    val lat: Double,
)

/** 内置原子分派器注册键（小写连字符归一形；11 类 + Kortex2 原生 GRID 第 12 类，§2.4-5） */
object BuiltinDispatcherKeys {
    const val ORG = "org"
    const val ROLE = "role"
    const val CREW = "crew"
    const val PERSON = "person"
    const val REGION_MAPPING = "region-mapping"
    const val ROSTER_DUTY = "roster-duty"
    const val EXPRESSION = "expression"
    const val SKILL = "skill"
    const val INITIATOR_SUPERIOR = "initiator-superior"

    /** 随流程运行时批（§6-16——R1 去流程化后无「上一节点办理人」来源，SPI 缝保留） */
    const val PREV_HANDLER_SUPERIOR = "prev-handler-superior"

    /** 容量维（起步 dispatcher_state 停用行，§7-9） */
    const val CAPACITY = "capacity"

    /** 在职收窄器（安全网载体）：仅 INTERSECT */
    const val ACTIVE = "active"

    /** 网格派单（Kortex2 原生第 12 类，2026-11-07 用户指令——分派域 §2.4.4） */
    const val GRID = "grid"
}

/** 配置 schema `x-keyCatalog` 注解值域（configSchema 词表，九类目录——前端 KeySetSelect 渲染消费，§4.2） */
object DispatcherKeyCatalogs {
    const val ORG = "ORG"
    const val ROLE = "ROLE"
    const val CREW = "CREW"

    /** 班组树键（D17，crewTreeKeys） */
    const val CREW_TREE = "CREW_TREE"
    const val PERSON = "PERSON"
    const val SKILL = "SKILL"
    const val ROSTER = "ROSTER"
    const val REGION = "REGION"

    /** 区域清单键（kx_region_list，geoListKeys） */
    const val REGION_LIST = "REGION_LIST"
}

/**
 * configSchema 字段级建构器（2026-11-15 分派器目录页落码阻塞项清偿——词表级 `type + x-*` 升
 * 字段级 `properties` 逐键自描述：目录页「配置参数」区逐键控件渲染且不提供 JSON 输入，
 * 键渲染不出来 = 不可配置）。x-* 注解词表单源（前端渲染依据，禁双侧漂移）：
 * - `x-keyCatalog` / `x-treeKeyCatalog` / `x-listKeyCatalog` → [DispatcherKeyCatalogs] 九目录
 * - `x-single` → 单选（键集收单选）；`x-mode` → 枚举模式下拉（值域走 `enum`）
 * - `x-script` → 多行脚本（带编译态）；`x-rowsEditor` → 有序结构化行编辑（array<object>）
 * - `x-alias` → 双通道取参兼容别名（person 的 target_username，D34）
 * 可映射键 = [AtomicDispatcher.inputSchema] 与 properties 同名键交集（双通道取参面），目录服务派生。
 */
object DispatcherConfigSchemas {
    /** 键集多选属性（array<string> + 目录注解；alias = 双通道兼容别名——person 的 target_username，D34） */
    fun keySet(
        title: String,
        catalog: String,
        single: Boolean = false,
        alias: String? = null,
    ): JsonObject =
        buildJsonObject {
            put("type", "array")
            put("title", title)
            put("items", buildJsonObject { put("type", "string") })
            put("x-keyCatalog", catalog)
            if (single) put("x-single", true)
            alias?.let { put("x-alias", it) }
        }

    /** 树键多选属性（array<string> + 树目录注解——CREW_TREE） */
    fun treeKeySet(
        title: String,
        catalog: String,
    ): JsonObject =
        buildJsonObject {
            put("type", "array")
            put("title", title)
            put("items", buildJsonObject { put("type", "string") })
            put("x-treeKeyCatalog", catalog)
        }

    /** 区域清单多选属性（array<string> + x-listKeyCatalog——geoListKeys） */
    fun regionListKeySet(title: String): JsonObject =
        buildJsonObject {
            put("type", "array")
            put("title", title)
            put("items", buildJsonObject { put("type", "string") })
            put("x-listKeyCatalog", DispatcherKeyCatalogs.REGION_LIST)
        }

    /** 文本属性（区划码等标量直配） */
    fun text(title: String): JsonObject =
        buildJsonObject {
            put("type", "string")
            put("title", title)
        }

    /** 多行脚本属性（x-script——编译态提示，QuickJS 单栈 D2） */
    fun script(title: String): JsonObject =
        buildJsonObject {
            put("type", "string")
            put("title", title)
            put("x-script", true)
        }

    /** 枚举模式属性（x-mode + enum 封闭值域） */
    fun modeEnum(
        title: String,
        values: List<String>,
    ): JsonObject =
        buildJsonObject {
            put("type", "string")
            put("title", title)
            put("x-mode", true)
            put("enum", buildJsonArray { values.forEach { add(JsonPrimitive(it)) } })
        }

    /** 整数属性 */
    fun int(title: String): JsonObject =
        buildJsonObject {
            put("type", "integer")
            put("title", title)
        }

    /** 布尔属性 */
    fun bool(title: String): JsonObject =
        buildJsonObject {
            put("type", "boolean")
            put("title", title)
        }

    /** 结构化行编辑属性（array<object>，x-rowsEditor——expression routes） */
    fun rowsEditor(
        title: String,
        itemProperties: JsonObject,
    ): JsonObject =
        buildJsonObject {
            put("type", "array")
            put("title", title)
            put("x-rowsEditor", true)
            put(
                "items",
                buildJsonObject {
                    put("type", "object")
                    put("properties", itemProperties)
                },
            )
        }

    /** object 形 configSchema（type + title + properties 逐键——全部配置键入 properties） */
    fun objectSchema(
        title: String,
        properties: Map<String, JsonObject>,
    ): JsonObject =
        buildJsonObject {
            put("type", "object")
            put("title", title)
            put(
                "properties",
                buildJsonObject { properties.forEach { (key, schema) -> put(key, schema) } },
            )
        }

    /** null 形 configSchema（安全网 / 免投影类——不渲染控件区） */
    fun nullSchema(): JsonObject = buildJsonObject { put("type", "null") }
}
