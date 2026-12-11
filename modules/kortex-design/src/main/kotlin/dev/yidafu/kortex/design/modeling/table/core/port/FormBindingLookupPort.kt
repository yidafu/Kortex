package dev.yidafu.kortex.design.modeling.table.core.port

/*
 * 表结构子域 → 表单子域的只读反查端口（模块化设计 §4.1 子域收口，批 2）：
 * 接口由消费方（table）声明、实现由提供方（form → infra/bridge）给出，依赖方向恒为 form → table。
 * 这是 table ↛ form 反向 import 清零的唯一缝（`DesignSubdomainDependencyTest` 规则钉住）。
 *
 * 两个消费面：
 *  - S2 方案生成的影响面报告：表 → 引用该表字段的表单及字段数（声明行不计入）；
 *  - M04 遗留聚合面 `/forms/{formKey}/schema-versions`：表单 → 其引用到的表清单。
 *
 * 端口只回吐最小读面（标识 + 计数），不回吐 form 侧 `FieldBindingRow`——否则调用方仍被绑在
 * form 的领域载体上，反向 import 只是换了个 import 目标。
 */

interface FormBindingLookupPort {
    /** 表被各表单引用的字段数（整表声明行不计入——同 `FieldBindingService.impactOf` 语义） */
    fun boundFieldCountsOfTable(tableName: String): Map<String, Int>

    /** 表单引用到的表清单（去重；含整表声明行——同 `FieldBindingService.getBindings` + distinct 等价） */
    fun boundTableNamesOfForm(formKey: String): List<String>
}
