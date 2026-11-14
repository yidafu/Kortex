# BPMN 真实生产语料（kortex-flow-compiler 回归门禁）

冻结语料：**13 份精选真实 Flowable 审批流 BPMN 2.0 XML**，作为 `BpmnCorpusCompileTest` 的回归门禁输入
（与 `BpmnXml` 手铸语料互补——手铸锁「构造 × 规则」矩阵，本语料锁「真实世界导出 × 编译器」行为面）。
**只读冻结**：任何文件变更都会改变 E0/E1/E2 断言基线；补充新语料须同步更新期望清单并全绿。

## 来源与甄选（2026-11-14）

导出全集 = 原生产测试环境 Flowable process-service 55 份（`GET /model/page` + `/model/{id}` metadata，
全量清单见 `manifest.json`）；按以下准则甄选 **13 份** 入库（同形克隆全砍）：

| 准则                             | 入选件                                                                                                                                                                                                                                                       |
| -------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| 缺陷件必保（E1 逐 id 锁定）      | `WaterSupplyRinseDailyApprovedModelKey` / `WaterSupplyRinseUnifiedApprovedModelKey`（inclusiveGateway 越子集）、`project-manage`（双死路径）                                                                                                                 |
| 复杂度锚必保（用户点名：热线族） | `GroupHotlineTaskUnifiedModelKey`（18 节点 / 28 边 / 8 排他网关 / 3 并行 MI / 17 条件边——全语料最复杂件）、`FyHotlineModelKey`（15/20/6 网关纯通过驳回链）、`HotlineTaskModelKey`（15/19/5 网关）、`GroupHotlineTaskModelKey`（9/10/2 网关 + 1 MI 紧凑混排） |
| 审批变体留代表                   | `HotlineTaskChargebackApprovalFlowModelKey`（退单审批 17 边）                                                                                                                                                                                                |
| MI 会签样本                      | `AbnormalReportMultiReviewerModelKey`（并行 MI × 2，E2-a 深断言）                                                                                                                                                                                            |
| 条件形态多样性留样               | `WaterSupplyRinseTerminateApproveModelKey`（level1–5Approver 多字面量 + `\|\|` 链）、`JilouDmaLeakDetector`（`isLeak ==true` 带空格形态）                                                                                                                    |
| 告警大图                         | `OriginWaterMonitorAlarmTaskWorkFlowModelKey`（19 边）                                                                                                                                                                                                       |
| 最小闭环样板                     | `WorksiteTerminateKey`（驳回回退申请人任务的最小回环）                                                                                                                                                                                                       |

淘汰代表：Fy*WaterSupply/Sewage 24 份（5–6 边同形克隆，最小回环形已被 WorksiteTerminate 覆盖）、
ProjectManageAdd* 8 份（4 边克隆）、AbnormalReporting / ParallelAbnormalReporting / AgreeTest /
CandidateTest（与 MultiReviewer 同形）、Jilou 其余两份、GroupHotline Delay/Reassign、
HotlineTask Delay/Reassign。

## 构造形态

start → userTask（`multiInstanceLoopCharacteristics` 会签，并行 MI 为主）→
exclusiveGateway（WaterSupplyRinse 两件含越子集 inclusiveGateway）→ end；条件全部为 UEL
`${outcome=='AGREE'}` 形态（CDATA 包裹）；扩展为 `flowable:assignee` / `flowable:formFieldValidation` /
`modeler:initiator-can-complete`；DI 同时使用 `bpmndi:` 标准前缀与旧 `omgdi:`/`omgdc:` 前缀
（同 namespaceURI，解析按 URI 不按前缀）。

## 实测基线（BpmnCompiler 1.0.0，甄选集内）

- **10 份零 issue 净编译**（携 IR + 确定性 irHash）——原系统导出的扩展属性/元素被容忍跳过，UEL 条件全过 V4；
- **3 份缺陷件**（E1 逐项锁定）：
  - `WaterSupplyRinseDailyApprovedModelKey` / `WaterSupplyRinseUnifiedApprovedModelKey`：
    `inclusiveGateway` 越 T0 子集 → `SUBSET_ELEMENT` 拒收不成节点 → 引用它的顺序流 `V1_REF_DANGLING`
    （4 / 6 条，级联可解释）；保存档（saveMode）降 WARNING 携草稿 IR；
  - `project-manage`：「付款录入」「回款录入」两 userTask 只有入边无出边——**原生产模型真实死路径**，
    `V1_DEAD_PATH` 点名两节点。

## 门禁

`BpmnCorpusCompileTest` 四层：E0 全语料不变式（零 PARSE / 结论良构）→ 确定性（双档各编两遍同
issues / IR / irHash）→ E1 缺陷清单（规则 → 元素逐项锁定 + 其余 10 份零 issue）→ E2 深断言样本
（MI 会签缺省 ALL / 越子集 saveMode 草稿降级 / 死路径点名 / 热线统一流复杂度锚 / Fy 热线链）。
编译器行为变化（序列化 schema / 规则语义 / COMPILER_VERSION 递进）导致本门禁红时，先核对差异是否为
预期演进，再同步更新期望清单。
