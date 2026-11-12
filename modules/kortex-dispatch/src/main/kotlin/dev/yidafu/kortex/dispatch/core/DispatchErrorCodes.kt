package dev.yidafu.kortex.dispatch.core

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * 分派域错误码（分派域核心设计 §2.7.2——段 4043x/4093x/4225x；码值已对
 * docs/design/错误码占用表.md 分派域段逐条核对一致；40901/40902 平台公共段同义复用）。
 */
object DispatchErrorCodes {
    /** 区域列表不存在 */
    val REGION_LIST_NOT_FOUND = ErrorCode(40430, "REGION_LIST_NOT_FOUND")

    /** 地理区域不存在 */
    val GEO_REGION_NOT_FOUND = ErrorCode(40431, "GEO_REGION_NOT_FOUND")

    /** 区域映射不存在 */
    val REGION_MAPPING_NOT_FOUND = ErrorCode(40432, "REGION_MAPPING_NOT_FOUND")

    /** 分派规则不存在 */
    val DISPATCH_RULE_NOT_FOUND = ErrorCode(40433, "DISPATCH_RULE_NOT_FOUND")

    /** 分派决策不存在 */
    val DISPATCH_DECISION_NOT_FOUND = ErrorCode(40434, "DISPATCH_DECISION_NOT_FOUND")

    /** 分派器类型不可用（未注册/停用——发布校验与启停端点专用，运行期空结果留痕不抛） */
    val DISPATCH_RESOLVER_TYPE_UNAVAILABLE = ErrorCode(40435, "DISPATCH_RESOLVER_TYPE_UNAVAILABLE")

    /** 系统列表保护（ADMIN 禁改禁停禁删） */
    val REGION_LIST_SYSTEM_PROTECTED = ErrorCode(40930, "REGION_LIST_SYSTEM_PROTECTED")

    /** 列表删除前置不满足（列表内仍有区域/仍被规则引用） */
    val REGION_LIST_DELETE_BLOCKED = ErrorCode(40931, "REGION_LIST_DELETE_BLOCKED")

    /** 区域删除前置不满足（仍被映射/子区域引用） */
    val GEO_REGION_DELETE_BLOCKED = ErrorCode(40932, "GEO_REGION_DELETE_BLOCKED")

    /** 同区域同类型同键映射重复 */
    val REGION_MAPPING_DUPLICATE = ErrorCode(40933, "REGION_MAPPING_DUPLICATE")

    /** 同 rule_key 已有活动草稿 */
    val DISPATCH_RULE_DRAFT_EXISTS = ErrorCode(40934, "DISPATCH_RULE_DRAFT_EXISTS")

    /** 已发布版本不可修改（调整 = 另存新草稿） */
    val DISPATCH_RULE_PUBLISHED_IMMUTABLE = ErrorCode(40935, "DISPATCH_RULE_PUBLISHED_IMMUTABLE")

    /** 规则删除前置不满足 */
    val DISPATCH_RULE_DELETE_BLOCKED = ErrorCode(40936, "DISPATCH_RULE_DELETE_BLOCKED")

    /** BUILTIN 规则本体锁定（rule_key/steps_json 越界改删） */
    val DISPATCH_RULE_SOURCE_FIELD_LOCKED = ErrorCode(40938, "DISPATCH_RULE_SOURCE_FIELD_LOCKED")

    /** 区域类型不在列表允许集 */
    val GEO_REGION_TYPE_NOT_ALLOWED = ErrorCode(42250, "GEO_REGION_TYPE_NOT_ALLOWED")

    /** 层级树越列表（parent_key 跨列表） */
    val GEO_REGION_PARENT_INVALID = ErrorCode(42251, "GEO_REGION_PARENT_INVALID")

    /** ADMIN 型区域区划码必填 */
    val GEO_REGION_ADMIN_CODE_REQUIRED = ErrorCode(42252, "GEO_REGION_ADMIN_CODE_REQUIRED")

    /** 规则发布校验失败（问题列表聚合随 data） */
    val DISPATCH_RULE_CONDITION_INVALID = ErrorCode(42253, "DISPATCH_RULE_CONDITION_INVALID")

    /** 投影变量声明非法（必填项类型/说明齐备、var_key 不重复） */
    val DISPATCH_RULE_INPUT_VARS_INVALID = ErrorCode(42254, "DISPATCH_RULE_INPUT_VARS_INVALID")

    /** 步骤配置非法（首步禁 INTERSECT / op 越界 supportedOps / 键集越界） */
    val DISPATCH_RULE_CONFIG_INVALID = ErrorCode(42255, "DISPATCH_RULE_CONFIG_INVALID")

    /** geo_list_keys_json 引用不存在或未启用 */
    val DISPATCH_RULE_GEO_LIST_INVALID = ErrorCode(42256, "DISPATCH_RULE_GEO_LIST_INVALID")

    /** 沙箱入参非法 */
    val DISPATCH_SANDBOX_INPUT_INVALID = ErrorCode(42257, "DISPATCH_SANDBOX_INPUT_INVALID")

    /** GeoJSON 几何非法（写路径收口） */
    val DISPATCH_GEO_GEOMETRY_INVALID = ErrorCode(42258, "DISPATCH_GEO_GEOMETRY_INVALID")
}
