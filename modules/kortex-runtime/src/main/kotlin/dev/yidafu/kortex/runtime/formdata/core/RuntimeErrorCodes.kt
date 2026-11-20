package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * 运行态错误码（表单域 §4.3/§4.11 面；码值先查 docs/design/错误码占用表.md——本面全部为
 * 表单域预留位复用 + 平台公共段，零新码：40901/40902/40302/42201/40490 平台公共段同义复用，
 * 40956-40959 写读接管族、40311/40312 提交管线步 90/100、42291-42296 九规则族、
 * 42264/42265/42268 截止/延期/坐标、40991 延期状态冲突——表单域段既有占用）。
 */
object RuntimeErrorCodes {
    /** 写接管键未备案（载体 A SPI lookup 未命中） */
    val WRITE_KEY_UNKNOWN = ErrorCode(40956, "FORM_DATA_WRITE_KEY_UNKNOWN")

    /** 写接管变更集非法（载体 B codec 结构校验失败） */
    val WRITE_CHANGESET_INVALID = ErrorCode(40957, "FORM_DATA_WRITE_CHANGESET_INVALID")

    /** 写接管脚本失败（载体 B QuickJS 求值/执行失败） */
    val WRITE_SCRIPT_FAILED = ErrorCode(40958, "FORM_DATA_WRITE_SCRIPT_FAILED")

    /** 读接管键未备案 */
    val READ_KEY_UNKNOWN = ErrorCode(40959, "FORM_DATA_READ_KEY_UNKNOWN")

    /** 草稿不存在或不属于当前操作人（deleted ∨ actor 不符同码——防枚举；工作台读面 §2-2-3） */
    val WO_DRAFT_NOT_FOUND = ErrorCode(40491, "WO_DRAFT_NOT_FOUND")

    /** 篡改检测（仅严格模式按 dataType 规范化比对——提交管线步 90） */
    val TAMPER_DETECT = ErrorCode(40311, "TAMPER_DETECT")

    /** 子表行操作非法（提交管线步 100） */
    val ROW_OPERATION = ErrorCode(40312, "ROW_OPERATION")

    /** 未知主字段（提交管线步 20） */
    val FIELD_EXISTENCE = ErrorCode(42291, "FIELD_EXISTENCE")

    /** 可编辑域越界（严格拒；非严格 Strip——提交管线步 40） */
    val EDITABLE_SCOPE = ErrorCode(42292, "EDITABLE_SCOPE")

    /** 截止字段只读硬拒（提交管线步 30——deadline 双写入口外全链只读） */
    val DEADLINE_LOCK = ErrorCode(42293, "DEADLINE_LOCK")

    /** 必填缺失（提交管线步 70） */
    val REQUIRED_FIELD = ErrorCode(42294, "REQUIRED_FIELD")

    /** 必填权威值批注（掩码剥离后权威值缺失——步 70 伴生码） */
    val REQUIRED_AUTHORITY = ErrorCode(42295, "REQUIRED_AUTHORITY_MISSING")

    /** validateScript 服务端权威拒（步 80） */
    val BUSINESS_VALIDATION = ErrorCode(42296, "BUSINESS_VALIDATION")

    /** 截止早于当前（onCreated 同事务拒——SLA 域移交表单域消费位） */
    val WO_DEADLINE_PAST = ErrorCode(42264, "WO_DEADLINE_PAST")

    /** 延期时间无效（新截止须晚于原截止；已超期须晚于当前——§4.9.2） */
    val WO_EXTENSION_TIME_INVALID = ErrorCode(42265, "WO_EXTENSION_TIME_INVALID")

    /** 坐标值域越界（longitude ±180 / latitude ±90——D45 坐标三列） */
    val WO_COORD_INVALID = ErrorCode(42268, "WO_COORD_INVALID")

    /** 延期状态冲突（在途申请已存在 / 非申请人撤回 / 非审批人操作——§4.9.2） */
    val WO_EXTENSION_STATE_CONFLICT = ErrorCode(40991, "WO_EXTENSION_STATE_CONFLICT")

    // ---- 中后置审批闸（§4.11.13——todo 11 P0-1 批；占用表表单域段顺延取号 2026-11-19） ----

    /** 办结闸在途互斥（裁定④：COMPLETION 在途禁 CANCEL 与异闸发起——命令入口判据 = 在途行存在性） */
    val WO_GATE_COMPLETION_IN_FLIGHT = ErrorCode(40928, "WO_GATE_COMPLETION_IN_FLIGHT")

    /** 同闸位在途防重（不变式 1 部分唯一索引 uk_wo_gate_inflight 23505 rethrowMapped） */
    val WO_GATE_DUPLICATE = ErrorCode(40929, "WO_GATE_DUPLICATE")

    /** 闸位行不存在（结论反查/撤回/查询——gateId 防枚举同码 404 段） */
    val WO_GATE_NOT_FOUND = ErrorCode(40441, "WO_GATE_NOT_FOUND")

    /** 闸位非法（词值封闭集外 / 申报通道不符〔CLOSE/CANCEL/TRANSFER 闸经 actions 通道〕/ 声明缺位） */
    val WO_GATE_INVALID = ErrorCode(42283, "WO_GATE_INVALID")
}
