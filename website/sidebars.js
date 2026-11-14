// 手写显式分类树（2026-11-07 用户裁定侧边栏分组）：
// docs/ 内 20+ 处 `.md` 路径文本互引（rewrite-plan / AGENTS.md / 域文档互指）且文档由并行会话批量产出，
// 物理搬移会大面积破坏引用——故 doc id 与路径零改动，分组收敛在本文件（虚拟分组）。
// 纪律：新增文档必须同步登记；website/scripts/check-sidebar.mjs 前置于 dev/build，漏登记即红。
// 侧边栏 label 用短名（页面标题仍是文档 H1 全称）。
// 核心设计排序 = 架构读序（2026-11-07 用户裁定）：主链（表单域→设计器→流程域→流程引擎→工作台读面）→ 主链支撑（分派/SLA）
// → 主数据（人员组织/排班值班）→ 横切（消息/统计/审计/接入）；包结构规范居组首、错误码占用表居末。测试用例镜像同序。
// 流程引擎 = 2026-11-10 自流程域核心设计.md 拆出（引擎本体：FL 裁定 + 七件套 + 差分门禁，节号零改动），紧随流程域。
// 顶层排序 = 业务读序（2026-11-09 用户裁定）：概要设计（系统是什么，升顶层居首）→ 工单业务流程（业务做什么）
// → 产品说明（用户用什么）→ 设计文档（怎么实现）→ 重写计划（怎么执行）。
const coreDesign = [
  { type: 'doc', id: 'design/包结构规范', label: '包结构规范' },
  { type: 'doc', id: 'design/设计模式与架构模式应用', label: '设计模式' },
  { type: 'doc', id: 'design/UI风格与布局规范', label: 'UI规范' },
  { type: 'doc', id: 'design/表单域核心设计', label: '表单域' },
  { type: 'doc', id: 'design/表单设计器核心设计', label: '表单设计器' },
  { type: 'doc', id: 'design/流程表单设计核心设计', label: '流程表单设计' },
  { type: 'doc', id: 'design/流程域核心设计', label: '流程域' },
  { type: 'doc', id: 'design/流程引擎核心设计', label: '流程引擎' },
  { type: 'doc', id: 'design/工单工作台读面核心设计', label: '工单工作台读面' },
  { type: 'doc', id: 'design/分派域核心设计', label: '分派域' },
  { type: 'doc', id: 'design/SLA域核心设计', label: 'SLA域' },
  { type: 'doc', id: 'design/人员组织域核心设计', label: '人员组织域' },
  { type: 'doc', id: 'design/排班值班域核心设计', label: '排班值班域' },
  { type: 'doc', id: 'design/消息通知域核心设计', label: '消息通知域' },
  { type: 'doc', id: 'design/统计报表域核心设计', label: '统计报表域' },
  { type: 'doc', id: 'design/审计域核心设计', label: '审计域' },
  { type: 'doc', id: 'design/接入集成域核心设计', label: '接入集成域' },
  { type: 'doc', id: 'design/错误码占用表', label: '错误码占用表' },
];

const testCaseIds = [
  'design/测试用例-表单域',
  'design/测试用例-流程域',
  'design/测试用例-工单工作台读面',
  'design/测试用例-分派域',
  'design/测试用例-SLA域',
  'design/测试用例-人员组织域',
  'design/测试用例-排班值班域',
  'design/测试用例-消息通知域',
  'design/测试用例-统计报表域',
  'design/测试用例-审计域',
  'design/测试用例-接入集成域',
  // 平台底座（2026-11-13）：kortex-common + kortex-script + kortex-flow-compiler 三模块——
  // 无域设计文档对应的横切平台件，测试用例镜像序列居末（核心设计序列无其槽位）。
  'design/测试用例-平台底座',
];

// 裁定归档（2026-11-08：已裁定条目与变更记录从正文整条移出，正文原位只留指针）：
// 2026-11-09 用户裁定退出侧边栏导航——归档页仍在站内生成（URL 不变，README 索引与域文档正文
// 指针共 39 处 markdown 链接继续可达），check-sidebar.mjs 同步排除 design/archive/ 前缀不要求登记。

// 工单业务流程梳理：2026-11-09 用户裁定整目录归档（现位于 docs/工单业务流程/_archive/工单业务流程梳理/），
// 不再使用、不再阅读——侧边栏分类与全部 doc id 随归档摘除（目录在 `_` 前缀下，Docusaurus/check-sidebar 均忽略）。

// 工单业务流程（2026-11-08 新增目录；2026-11-09 重组为按业务族 13 个子目录，族档与类型配置卡同居）：
// 业务流程文档 = 业务语义档（业务描述/字段/流程定义/测试要点），与归档证据档一档对一档，
// 档头以纯文本指回 _archive/ 证据基线（禁 markdown 链接，onBrokenLinks: throw）。
// 口径文档 _模板与口径 为 `_` 前缀不入站点；分类入口 = INDEX.md（58 码反查 + 目录树）。
const ticketBizFlowGroups = {
  异常上报: ['10100-异常上报'], // 10200–11000 九张卡已并入族档（2026-11-14 并档裁定）
  营帐业务: [
    '20100-营帐业务', // 20200/20300/20400 卡已并入族档——抄表类四码并档；20800 入户服务已删除（2026-11-14 裁定）
    '20500-水费催缴',
    '20600-突击换表',
    '20700-用户验表',
  ],
  管网巡检与生产任务: [
    '00-总览与公共机制', // 族总览：族内公共口径唯一出处（2026-11-14 巡检系统专项深梳重写裁定）
    '30100-管线巡检', // 2026-11-14 六档均以专项深梳材料为基础重写，深度业务参考形态
    '30200-小区巡检',
    '30300-工地巡护',
    '30400-管道冲洗',
    '30500-阀门巡检',
    '30600-管网检漏',
    '30700-临时计划', // 非工单类型——临时/周期计划调度载体机制档（2026-11-14 新增）
  ],
  二供清洗: ['40100-二供清洗', '40200-水箱清洗都管'],
  三来工单: ['50100-三来工单'], // 热线深度参考档已覆盖原族档成为唯一族档（2026-11-14 裁定）
  // 水表报警族（50200/50300 同名空壳码）已整族删除（2026-11-14 裁定）
  一网统管告警: ['60100-一网统管告警', '60400-计划性报备'], // 60200/60300 卡已并入族档；60400 计划性报备并族（2026-11-14 裁定）
  省厅一网统管告警: ['70100-省厅一网统管告警'], // 70200/70300 卡已并入族档（2026-11-14 并档裁定）
  水力模型告警: ['80100-水力模型告警'], // 80200–80600 卡已并入 80100 族档（2026-11-14 并档裁定）
  计漏: [
    '90100-集中器报警',
    '90200-探头安装拆除',
    '90300-听漏仪DMA报警', // 90400 卡已并入族档；90301/90401 抢修壳码重复档已删、事实并入 §四（2026-11-14 裁定）
    '90500-远传表报警', // 90600 卡已并入族档（2026-11-14 并档裁定）
  ],
  二次供水模板工单: [
    '110100-二次供水模板工单',
    '110200-水质仪表加药及维护',
    '110300-水质仪表清洗管道',
  ],
  原水: [
    'YS10100-原水监测报警',
    'YS10200-数字孪生安全监测',
    'YS10300-数字孪生闸阀安全',
    'YS20100-原水巡检维保',
    'YS30100-原水故障维修',
  ],
  // 2026-11-13 新增迁移参考档族（PMS→工单中心合同审批八流程：A 组合同类 01–04 + B 组立项/采购类 05–08；
  // 2026-11-14 补全 B 组四档并清洗为纯业务口径；非数字码故殿后，自带 00–08 序号，非「族档+卡」两级形态）
  合同审批: [
    '00-总览与迁移对照',
    '01-经营合同',
    '02-采购合同',
    '03-其他合同',
    '04-合同变更',
    '05-立项已签合同',
    '06-立项未签合同',
    '07-采购文件',
    '08-采购结果',
  ],
};

// 根条目（00-公共约定）+ 14 个业务族子分组（族档在前、配置卡随其后，族内按类型码序；迁移参考档族殿后）
const ticketBizFlowItems = [
  { type: 'doc', id: '工单业务流程/00-公共约定', label: '00-公共约定' },
  ...Object.entries(ticketBizFlowGroups).map(([group, stems]) => ({
    type: 'category',
    label: group,
    collapsed: true,
    items: stems.map((stem) => ({ type: 'doc', id: `工单业务流程/${group}/${stem}`, label: stem })),
  })),
];


// 产品说明（2026-11-08）：面向业务/测试的功能说明文档（一功能一文件，docs/product/），与研发向设计文档分目录分栏。
// 覆盖序 = 工单主链读序（镜像设计文档架构读序）：主链（表单设计→填报→审批流程→审批任务→工作台→分派→SLA）
// → 主数据（字典工单类型→人员组织→排班值班）→ 横切（通知→统计→审计→接入）。全量 15 篇，功能全覆盖。
const productIds = [
  { type: 'doc', id: 'product/数据表建模与DDL', label: '数据表建模与DDL' },
  { type: 'doc', id: 'product/表单设计与发布', label: '流程表单设计发布' },
  { type: 'doc', id: 'product/表单填报与提交', label: '表单填报提交' },
  { type: 'doc', id: 'product/审批流程搭建与发布', label: '审批流程发布' },
  { type: 'doc', id: 'product/审批任务处理', label: '审批任务处理' },
  { type: 'doc', id: 'product/工单办理与跟踪', label: '工单办理跟踪' },
  { type: 'doc', id: 'product/工单分派', label: '工单分派' },
  { type: 'doc', id: 'product/SLA时效管理', label: 'SLA时效' },
  { type: 'doc', id: 'product/字典与工单类型管理', label: '字典与工单类型' },
  { type: 'doc', id: 'product/人员组织管理', label: '人员组织' },
  { type: 'doc', id: 'product/排班值班管理', label: '排班值班' },
  { type: 'doc', id: 'product/通知规则与触达', label: '通知规则' },
  { type: 'doc', id: 'product/统计看板与报表', label: '统计报表' },
  { type: 'doc', id: 'product/审计日志查询', label: '审计日志' },
  { type: 'doc', id: 'product/机器通道接入', label: '机器通道' },
];

const byStem = (ids) => ids.map((id) => ({ type: 'doc', id, label: id.split('/').pop() }));

const sidebars = {
  // 顶层 = 业务读序（2026-11-09 用户裁定）：概要设计 → 工单业务流程 → 产品说明 → 设计文档 → 重写计划
  docs: [
    { type: 'doc', id: 'design/Kortex概要设计', label: '概要设计' }, // 全系统汇编读序入口（2026-11-08），2026-11-09 升顶层居首
    {
      type: 'category',
      label: '工单业务流程',
      collapsed: true,
      link: { type: 'doc', id: '工单业务流程/INDEX' }, // 分类入口 = INDEX（58 码反查 + 目录树）
      items: ticketBizFlowItems,
    },
    {
      type: 'category',
      label: '产品说明',
      items: productIds,
    },
    {
      type: 'category',
      label: '设计文档',
      link: { type: 'doc', id: 'design/README' }, // docs/design/README.md（doc id 保留 README stem，路由 slug 剥离为 /docs/design）
      items: [
        ...coreDesign.slice(0, 3), // 包结构规范 + 设计模式 + UI规范 = 平台级规范，居组首不进核心设计子组
        { type: 'category', label: '核心设计', items: coreDesign.slice(3) },
        { type: 'category', label: '测试用例', items: testCaseIds.map((id) => ({ type: 'doc', id, label: id.split('-')[1] })) },
        { type: 'doc', id: 'design/ui/README', label: 'UI 设计稿' },
      ],
    },
    { type: 'doc', id: 'rewrite-plan', label: '重写计划' },
  ],
};
module.exports = sidebars;
