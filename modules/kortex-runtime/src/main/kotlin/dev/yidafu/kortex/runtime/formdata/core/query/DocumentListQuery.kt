package dev.yidafu.kortex.runtime.formdata.core.query

import java.time.OffsetDateTime

/*
 * 读面 core 值对象（工单工作台读面核心设计 §2-8 QueryModels——DocumentListQuery 就近 Models 定式；
 * wire 投影在 web 层 mapper）。
 */

/** 列表查询参数族（GET /form-data 线参数一一对应；scope/docStatus/deadlineFilter/sort 词表校验在 core 入口） */
data class DocumentListQuery(
    val scope: String,
    val actor: String,
    val handlerActor: String? = null,
    val poolKey: String? = null,
    val formKey: String? = null,
    val woTypeCode: String? = null,
    val woTypeSubCode: String? = null,
    val deptCode: String? = null,
    val docStatus: String? = null,
    val deadlineFilter: String? = null,
    val startedByMine: Boolean = false,
    val startedFrom: OffsetDateTime? = null,
    val startedTo: OffsetDateTime? = null,
    val keyword: String? = null,
    val sort: String? = null,
    val page: Int = 1,
    val size: Int = 20,
    /** 服务端单源窗口锚（UPCOMING [now, now+24h) / OVERDUE 直判 / mark 直判——测试注入固定时刻） */
    val now: OffsetDateTime = OffsetDateTime.now(),
)
