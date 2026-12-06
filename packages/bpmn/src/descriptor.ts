/**
 * kortex: BPMN 扩展属性 moddle 描述符（K2 裁剪版）。
 *
 * 单一契约源 = 后端 kortex-flow-compiler 解析白名单（modules/kortex-flow-compiler BpmnParser
 * NS_KORTEX = "http://kortex.dev/bpmn"）：本描述符与编译器 family 词表逐一同构——
 * **节点级**（挂 UserTask/StartEvent 的 extensionElements）：formBinding / assignee /
 *   approval / timeoutAction / messageRuleKeys / operations / dispatch / serviceTask；
 * **流程级**（挂 process 的 extensionElements）：flowConfig。
 * 白名单外 family 在后端解析记 SUBSET_ELEMENT 拦发布——画布不得引入额外 family（原仓
 * form/binding/dispatchBindings 等旧族不迁移，防「画布产出 → 编译器拒收」断链）。
 *
 * 属性面 = 编译器 AttrParsers/IrEmitter 读取键全集（attrs 自由串映射，前端声明同键同型）：
 * - formBinding：formKey（必携）/ versionPolicy（FIXED|FOLLOW_LATEST）/ fixedVersion /
 *   formVersion（草稿写侧 ProcessDraftXml 遗留键——声明承载保往返）/ blocks / editableBlocks（CSV）
 * - assignee：ruleKey / role / fixedUsers（CSV）/ expression
 * - approval：policy（ALL|ANY|M_OF_N）/ m
 * - timeoutAction：actions（CSV，引擎内三值 ∪ 跨域三键）
 * - messageRuleKeys：keys（CSV）
 * - operations：rejectEnabled / transferEnabled（严格布尔）/ rejectMode（JUMP|TERMINATE）/ rejectToNodes（CSV）
 * - dispatch：**元素文本** = 分派 DSL JSON 原文（isBody——ProcessDraftXml.appendDispatch textContent
 *   载体；编译器零承载仅放行）
 * - serviceTask：T1 服务任务属性族（carrier SPI|HTTP 缺省 SPI / spiTypeKey / url / method 缺省
 *   POST / timeoutMs 缺省 3000 / retryCount 缺省 0 / requestMapping / responseMapping /
 *   failureMode CONTINUE|ROUTE 缺省 CONTINUE——原仓 moddle ServiceTask 9 属性齐收，M11 §4.11）
 * - flowConfig：recallEnabled（布尔）/ transferredHandlerVisibility（ALL|CURRENT）
 */

/** 扩展命名空间 URI（与后端编译器 NS_KORTEX 逐字对齐；漂移即 SUBSET 全拦） */
export const KORTEX_NAMESPACE_URI = "http://kortex.dev/bpmn";
export const KORTEX_PREFIX = "kortex";

/** 表单版本策略（kortex:formBinding@versionPolicy，编译器 V2 值域） */
export type FormVersionPolicy = "FIXED" | "FOLLOW_LATEST";

/** 驳回方式（kortex:operations@rejectMode，M05 §2.2：JUMP 回跳〔缺省〕/ TERMINATE 终止） */
export type RejectMode = "JUMP" | "TERMINATE";

/** 转办后原处理人待办可见性（kortex:flowConfig@transferredHandlerVisibility，编译器缺省 ALL） */
export type TransferredHandlerVisibility = "ALL" | "CURRENT";

/** 会签策略（kortex:approval@policy，V5 值域；MI 缺省 ALL） */
export type ApprovalPolicy = "ALL" | "ANY" | "M_OF_N";

export const KortexModdleDescriptor = {
  name: "Kortex",
  uri: KORTEX_NAMESPACE_URI,
  prefix: KORTEX_PREFIX,
  xml: { tagAlias: "lowerCase" },
  types: [
    {
      superClass: ["Element"],
      // 节点表单绑定（kortex:formBinding，R13 块模型 + R15 §6.3）：blocks = 展示态块集 CSV ∪
      // editableBlocks = 编辑态块集 CSV（编辑蕴含展示）；fixedVersion 仅 FIXED 策略携带
      name: "FormBinding",
      properties: [
        { name: "formKey", type: "String", isAttr: true, required: true },
        { name: "versionPolicy", type: "String", isAttr: true },
        { name: "fixedVersion", type: "Integer", isAttr: true },
        { name: "formVersion", type: "Integer", isAttr: true },
        { name: "blocks", type: "String", isAttr: true },
        { name: "editableBlocks", type: "String", isAttr: true },
      ],
    },
    {
      superClass: ["Element"],
      // 节点办理人（kortex:assignee，编译器 toAssignee 四键；多键并存时引擎按
      // ruleKey > fixedUsers > role > expression 优先序消费——画布只承载原文）
      name: "Assignee",
      properties: [
        { name: "ruleKey", type: "String", isAttr: true },
        { name: "role", type: "String", isAttr: true },
        { name: "fixedUsers", type: "String", isAttr: true },
        { name: "expression", type: "String", isAttr: true },
      ],
    },
    {
      superClass: ["Element"],
      // 会签策略（kortex:approval，V5：m 仅 M_OF_N 携带且 ≥1；MI 顺序语义由宿主
      // multiInstanceLoopCharacteristics@isSequential 承载，不入本元素）
      name: "Approval",
      properties: [
        { name: "policy", type: "String", isAttr: true },
        { name: "m", type: "Integer", isAttr: true },
      ],
    },
    {
      superClass: ["Element"],
      // 节点超时动作集（kortex:timeoutAction@actions——CSV 多值，V3 值域外整臂拒发布）
      name: "TimeoutAction",
      properties: [{ name: "actions", type: "String", isAttr: true }],
    },
    {
      superClass: ["Element"],
      // 节点消息规则键集（kortex:messageRuleKeys@keys——CSV 多值；空段即 V4 issue）
      name: "MessageRuleKeys",
      properties: [{ name: "keys", type: "String", isAttr: true }],
    },
    {
      superClass: ["Element"],
      // 节点操作开关（kortex:operations）：rejectEnabled/transferEnabled 缺省 true（编译器
      // 严格布尔解析——缺省即开，与 V11 词表对齐）；rejectToNodes = 驳回白名单 CSV
      name: "Operations",
      properties: [
        { name: "rejectEnabled", type: "Boolean", isAttr: true },
        { name: "transferEnabled", type: "Boolean", isAttr: true },
        { name: "rejectMode", type: "String", isAttr: true },
        { name: "rejectToNodes", type: "String", isAttr: true },
      ],
    },
    {
      superClass: ["Element"],
      // 节点分派 DSL（kortex:dispatch——§7.2 DSL JSON 原文随元素文本；编译器零承载放行，
      // R15-4 联合发布经 DispatchRuleCompilePort 另路编译）
      name: "Dispatch",
      properties: [{ name: "body", type: "String", isBody: true }],
    },
    {
      superClass: ["Element"],
      // T1 服务任务属性族（kortex:serviceTask，编译器 toServiceTaskNode 九键——缺省值与
      // 原仓 moddle ServiceTask 对齐；V3 静态值域后端拦，画布承载原文）
      name: "ServiceTask",
      properties: [
        { name: "carrier", type: "String", isAttr: true, default: "SPI" },
        { name: "spiTypeKey", type: "String", isAttr: true },
        { name: "url", type: "String", isAttr: true },
        { name: "method", type: "String", isAttr: true, default: "POST" },
        { name: "timeoutMs", type: "Integer", isAttr: true, default: 3000 },
        { name: "retryCount", type: "Integer", isAttr: true, default: 0 },
        { name: "requestMapping", type: "String", isAttr: true },
        { name: "responseMapping", type: "String", isAttr: true },
        { name: "failureMode", type: "String", isAttr: true, default: "CONTINUE" },
      ],
    },
    {
      superClass: ["Element"],
      // 流程级配置（kortex:flowConfig，编译器 toFlowConfig 两键；仅 process 级 extensionElements
      // 接收——subProcess 级出现记 SUBSET）
      name: "FlowConfig",
      properties: [
        { name: "recallEnabled", type: "Boolean", isAttr: true },
        { name: "transferredHandlerVisibility", type: "String", isAttr: true },
      ],
    },
  ],
};
