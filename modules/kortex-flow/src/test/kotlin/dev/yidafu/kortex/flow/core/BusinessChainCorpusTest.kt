package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.ActivityInstState
import dev.yidafu.kortex.flow.core.kernel.ExecutionState
import dev.yidafu.kortex.flow.core.kernel.FlowEventTypes
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.engine.TaskRow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe

/**
 * 业务流程驱动语料内核单测（BF-\* 用例族的 Kotlin 落码面——以大工单中心
 * 62 码业务链为语料源反推，验证真实链在 T0 子集内可组装、可驱动、可驳回、可收敛）。
 * 每条用例 KDoc 挂 BF 编号 + 业务族锚点；语义面（命令/MI/网关原语本身的正误）归 KernelCommandsTest /
 * KernelEngineTest，本类只断言链级组装行为，与语义面互为表里。
 */
class BusinessChainCorpusTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ---- 合同审批族（JYHT：14 节点长链压缩形）----

        /**
         * BF-01/BF-03（经营合同 JYHT）：经营发展部 → 市场营销部两段串行 MI 保序逐人递产；
         * needCountersignerApproval / needChairmanApproval 双布尔轴取 false → 双网关默认臂直达上传定稿，
         * 会签段与董事长节点零实例化，全程贯通至 INSTANCE_COMPLETED。
         */
        test("合同审批主链免会签免董事长臂全程贯通") {
            val h =
                Harness(
                    contractIr(
                        counterCond = "\${needCountersignerApproval == false}",
                        chairmanCond = "\${needChairmanApproval == false}",
                    ),
                    assignment = contractAssignment(),
                )
            h.start("HT-JYHT-0001")
            h.store.root("HT-JYHT-0001").activityId shouldBe "submit"
            completeByNode(h, "HT-JYHT-0001", "submit", "alice")
            completeByNode(h, "HT-JYHT-0001", "deptLeader", "alice")
            completeByNode(h, "HT-JYHT-0001", "legal", "alice")
            completeByNode(h, "HT-JYHT-0001", "contractAdmin", "alice")

            // 串行 MI：经营发展部三人保序逐人——任一时刻该段仅一个活动任务（候选逐人递进）
            (serialMiActive(h, "HT-JYHT-0001", "bizDevMi").map { it.candidateUsers }) shouldBe listOf(listOf("d1"))
            completeByNode(h, "HT-JYHT-0001", "bizDevMi", "d1")
            (serialMiActive(h, "HT-JYHT-0001", "bizDevMi").map { it.candidateUsers }) shouldBe listOf(listOf("d2"))
            completeByNode(h, "HT-JYHT-0001", "bizDevMi", "d2")
            (serialMiActive(h, "HT-JYHT-0001", "bizDevMi").map { it.candidateUsers }) shouldBe listOf(listOf("d3"))
            completeByNode(h, "HT-JYHT-0001", "bizDevMi", "d3")
            (serialMiActive(h, "HT-JYHT-0001", "mktMi").map { it.candidateUsers }) shouldBe listOf(listOf("m1"))
            completeByNode(h, "HT-JYHT-0001", "mktMi", "m1")
            (serialMiActive(h, "HT-JYHT-0001", "mktMi").map { it.candidateUsers }) shouldBe listOf(listOf("m2"))
            completeByNode(h, "HT-JYHT-0001", "mktMi", "m2")

            // 双布尔轴 false：会签段与董事长零实例化，默认臂直达上传定稿
            h.store.root("HT-JYHT-0001").activityId shouldBe "uploadFinal"
            (h.store.tasksOf("HT-JYHT-0001").none { it.nodeKey == "counterMi" || it.nodeKey == "chairman" }).shouldBeTrue()
            completeByNode(h, "HT-JYHT-0001", "uploadFinal", "alice")
            completeByNode(h, "HT-JYHT-0001", "stamp", "alice")
            completeByNode(h, "HT-JYHT-0001", "confirm", "alice")
            h.store.root("HT-JYHT-0001").state shouldBe ExecutionState.COMPLETED
        }

        /**
         * BF-02/BF-03（01-经营合同）：needCountersignerApproval / needChairmanApproval 双轴取 true →
         * 会签人并行 MI（ALL 全过方过）+ 董事长臂依次实例化；段内并行两任务同现，逐票收敛。
         */
        test("合同审批主链会签臂与董事长臂全程贯通") {
            val h =
                Harness(
                    contractIr(
                        counterCond = "\${needCountersignerApproval == true}",
                        chairmanCond = "\${needChairmanApproval == true}",
                    ),
                    assignment = contractAssignment(),
                )
            h.start("HT-JYHT-0002")
            listOf("submit", "deptLeader", "legal", "contractAdmin").forEach { node ->
                completeByNode(h, "HT-JYHT-0002", node, "alice")
            }
            listOf("d1", "d2", "d3").forEach { completeByNode(h, "HT-JYHT-0002", "bizDevMi", it) }
            listOf("m1", "m2").forEach { completeByNode(h, "HT-JYHT-0002", "mktMi", it) }

            // 会签人并行 MI：两任务同现，单票过不收敛，全员通过方放行
            activeTasks(h, "HT-JYHT-0002", "counterMi").size shouldBe 2
            completeByNode(h, "HT-JYHT-0002", "counterMi", "c1")
            h.store.root("HT-JYHT-0002").state shouldBe ExecutionState.RUNNING
            completeByNode(h, "HT-JYHT-0002", "counterMi", "c2")

            // 董事长臂：needChairmanApproval == true 实例化
            h.store.root("HT-JYHT-0002").activityId shouldBe "chairman"
            completeByNode(h, "HT-JYHT-0002", "chairman", "alice")
            completeByNode(h, "HT-JYHT-0002", "uploadFinal", "alice")
            completeByNode(h, "HT-JYHT-0002", "stamp", "alice")
            completeByNode(h, "HT-JYHT-0002", "confirm", "alice")
            h.store.root("HT-JYHT-0002").state shouldBe ExecutionState.COMPLETED
        }

        /**
         * BF-04（01-经营合同：九审批节点驳回回边全宿「发起人发起」）：部门负责人 / 法务 / 合同管理员
         * 三代表节点逐一驳回——JUMP 域级打断回同一宿主节点重建，被驳节点任务以 REJECT 票终结、
         * 活动实例 CANCELLED_BY_REJECT_SCOPE（其余六节点同构不重复断言）。
         */
        test("合同审批驳回回边同宿发起人发起") {
            val h =
                Harness(
                    contractIr(
                        counterCond = "\${needCountersignerApproval == false}",
                        chairmanCond = "\${needChairmanApproval == false}",
                    ),
                    assignment = contractAssignment(),
                )
            h.start("HT-JYHT-0003")
            val path = listOf("submit", "deptLeader", "legal", "contractAdmin")
            for (approver in listOf("deptLeader", "legal", "contractAdmin")) {
                // 每轮自宿主重走至被驳节点停靠再驳回
                path.takeWhile { it != approver }.forEach { completeByNode(h, "HT-JYHT-0003", it, "alice") }
                val receipt =
                    h.dispatcher.dispatch(FlowCommand.Reject(activeTask(h, "HT-JYHT-0003", approver).id, "submit", "退回修改", "alice"))
                receipt.summary["target"] shouldBe "submit"
                h.store.root("HT-JYHT-0003").activityId shouldBe "submit"
                val rejected = h.store.tasksOf("HT-JYHT-0003").single { it.nodeKey == approver && it.vote == Vote.REJECT }
                rejected.state shouldBe TaskState.COMPLETED
                (
                    h.store
                        .instsOf("HT-JYHT-0003")
                        .single { it.id == rejected.activityInstId }
                        .state
                ) shouldBe ActivityInstState.CANCELLED_BY_REJECT_SCOPE
                h.publisher
                    .types()
                    .contains(FlowEventTypes.ACTIVITY_CANCELLED)
                    .shouldBeTrue()
            }
        }

        /**
         * BF-05（01-经营合同：盖章驳回唯一例外宿「上传定稿」）：rejectToNodes 白名单限界
         * 驳回至「发起人发起」越界拒 40967，驳回至「上传定稿」放行并重建。
         */
        test("盖章特殊驳回归属上传定稿与白名单限界") {
            val h =
                Harness(
                    contractIr(
                        counterCond = "\${needCountersignerApproval == false}",
                        chairmanCond = "\${needChairmanApproval == false}",
                    ),
                    assignment = contractAssignment(),
                )
            h.start("HT-JYHT-0004")
            listOf("submit", "deptLeader", "legal", "contractAdmin").forEach { node ->
                completeByNode(h, "HT-JYHT-0004", node, "alice")
            }
            listOf("d1", "d2", "d3").forEach { completeByNode(h, "HT-JYHT-0004", "bizDevMi", it) }
            listOf("m1", "m2").forEach { completeByNode(h, "HT-JYHT-0004", "mktMi", it) }
            completeByNode(h, "HT-JYHT-0004", "uploadFinal", "alice")
            val stampTask = activeTask(h, "HT-JYHT-0004", "stamp")
            assertCode(40967) { h.dispatcher.dispatch(FlowCommand.Reject(stampTask.id, "submit", "越界驳回", "alice")) }
            val receipt = h.dispatcher.dispatch(FlowCommand.Reject(stampTask.id, "uploadFinal", "定稿退回", "alice"))
            receipt.summary["target"] shouldBe "uploadFinal"
            h.store.root("HT-JYHT-0004").activityId shouldBe "uploadFinal"
            completeByNode(h, "HT-JYHT-0004", "uploadFinal", "alice")
            completeByNode(h, "HT-JYHT-0004", "stamp", "alice")
            completeByNode(h, "HT-JYHT-0004", "confirm", "alice")
            h.store.root("HT-JYHT-0004").state shouldBe ExecutionState.COMPLETED
        }

        // ---- 水力模型告警（80100，一期先导：机器建单无闸直抵） ----

        /**
         * BF-12（水力模型告警/80100）：机器主体（sys:hyd-model）建单无审批闸直抵派单节点，
         * startedBy 留痕机器身份。
         */
        test("水力模型机器建单直抵派单") {
            val h = Harness(ir80100(), assignment = modelAssignment())
            h.dispatcher.dispatch(FlowCommand.Start("WO-80100-0001", "proc", "sys:hyd-model", null))
            h.store.root("WO-80100-0001").activityId shouldBe "dispatch"
            h.store.root("WO-80100-0001").startedBy shouldBe "sys:hyd-model"
            h.store.tasksOf("WO-80100-0001").size shouldBe 1
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_STARTED)
                .shouldBeTrue()
        }

        /**
         * BF-13/BF-16/BF-42（80100 handlerList：派单候选集抢单）：名单外签收拒 40950；
         * 先到先得——首个签收清候选，后者 40965；签收后名单外办理拒 40950。
         */
        test("派单抢单先到先得与名单外守卫") {
            val h = Harness(ir80100(), assignment = modelAssignment())
            h.start("WO-80100-0002")
            val dispatch = activeTask(h, "WO-80100-0002", "dispatch")
            assertCode(40950) { h.dispatcher.dispatch(FlowCommand.Claim(dispatch.id, "h9")) }
            h.dispatcher.dispatch(FlowCommand.Claim(dispatch.id, "h1"))
            assertCode(40965) { h.dispatcher.dispatch(FlowCommand.Claim(dispatch.id, "h2")) }
            assertCode(40950) { h.dispatcher.dispatch(FlowCommand.TaskComplete(dispatch.id, Vote.APPROVE, null, "h9", null)) }
            completeByNode(h, "WO-80100-0002", "dispatch", "h1")
            h.store.root("WO-80100-0002").activityId shouldBe "handle"
        }

        /** BF-14/BF-15（80100 驳回支/转派）：审核驳回退回原处置人（回边宿 = 处置节点，不重走派单）；转派换人 + 越权守卫。*/
        test("水力模型审核驳回退回处置与转派") {
            val h = Harness(ir80100(), assignment = modelAssignment())
            h.start("WO-80100-0003")
            completeByNode(h, "WO-80100-0003", "dispatch", "h1")
            val handle = activeTask(h, "WO-80100-0003", "handle")
            h.dispatcher.dispatch(FlowCommand.Claim(handle.id, "h1"))
            completeByNode(h, "WO-80100-0003", "handle", "h1")
            // 审核驳回 → 退回处置节点重建，派单节点不再经过
            val review = activeTask(h, "WO-80100-0003", "review")
            h.dispatcher.dispatch(FlowCommand.Reject(review.id, "handle", "处置不合格", "r1"))
            h.store.root("WO-80100-0003").activityId shouldBe "handle"
            (h.store.tasksOf("WO-80100-0003").none { it.nodeKey == "dispatch" && !it.state.isFinal }).shouldBeTrue()

            // 转派：现任处置人可转，名单外转派拒
            val handle2 = activeTask(h, "WO-80100-0003", "handle")
            h.dispatcher.dispatch(FlowCommand.Claim(handle2.id, "h1"))
            assertCode(40950) { h.dispatcher.dispatch(FlowCommand.Transfer(handle2.id, "h2", "h9")) }
            h.dispatcher.dispatch(FlowCommand.Transfer(handle2.id, "h2", "h1"))
            activeTask(h, "WO-80100-0003", "handle").assignee shouldBe "h2"
            h.publisher
                .types()
                .contains(FlowEventTypes.TASK_TRANSFERRED)
                .shouldBeTrue()
        }

        // ---- 一网统管告警（60100，一期先导：双硬条件 join 收敛） ----

        /** BF-17（60100）：三路齐到才放行，由原根执行收尾。*/
        test("一网统管双硬条件join收敛") {
            val h = Harness(ir60100(), assignment = modelAssignment())
            h.start("WO-60100-0001")
            completeByNode(h, "WO-60100-0001", "review1", "alice")
            h.store.root("WO-60100-0001").activityId shouldBe "join"
            h.store.root("WO-60100-0001").state shouldBe ExecutionState.RUNNING
            completeByNode(h, "WO-60100-0001", "recheck", "alice")
            h.store.root("WO-60100-0001").state shouldBe ExecutionState.RUNNING
            val last =
                h.store
                    .tasksOf("WO-60100-0001")
                    .single { it.nodeKey == "review2" && !it.state.isFinal }
            val receipt = h.dispatcher.dispatch(FlowCommand.TaskComplete(last.id, Vote.APPROVE, null, "alice", null))
            receipt.summary["outcome"] shouldBe "INSTANCE_COMPLETED"
            h.store.root("WO-60100-0001").state shouldBe ExecutionState.COMPLETED
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_COMPLETED)
                .shouldBeTrue()
            (h.store.tasksOf("WO-60100-0001").all { it.state.isFinal }).shouldBeTrue()
        }

        // ---- 计漏·听漏仪/DMA 报警（90300：hasLeak 布尔分支双路） ----

        /**
         * BF-27（计漏/90300 hasLeak=true 支）：有漏 → 检漏审核 → 抢修接单（须为被派抢修人员）→
         * 抢修审核——名单外接单拒 40950，三段链贯通。
         */
        test("听漏报警有漏支三段链与接单守卫") {
            val h = Harness(ir90300("\${hasLeak == true}"), assignment = leakAssignment())
            h.start("WO-90300-0001")
            h.store.root("WO-90300-0001").activityId shouldBe "leakAudit"
            completeByNode(h, "WO-90300-0001", "leakAudit", "alice")
            val claim = activeTask(h, "WO-90300-0001", "repairClaim")
            assertCode(40950) { h.dispatcher.dispatch(FlowCommand.Claim(claim.id, "rp9")) }
            h.dispatcher.dispatch(FlowCommand.Claim(claim.id, "rp1"))
            completeByNode(h, "WO-90300-0001", "repairClaim", "rp1")
            completeByNode(h, "WO-90300-0001", "repairAudit", "alice")
            h.store.root("WO-90300-0001").state shouldBe ExecutionState.COMPLETED
        }

        /** BF-27（90300 hasLeak=false 支）：无漏 → 检漏人员本人直接抢修反馈，跳过审核链直达完成。*/
        test("听漏报警无漏支本人直接反馈") {
            val h = Harness(ir90300("\${hasLeak == false}"), assignment = leakAssignment())
            h.start("WO-90300-0002")
            h.store.root("WO-90300-0002").activityId shouldBe "selfRepair"
            (h.store.tasksOf("WO-90300-0002").none { it.nodeKey == "leakAudit" }).shouldBeTrue()
            completeByNode(h, "WO-90300-0002", "selfRepair", "alice")
            h.store.root("WO-90300-0002").state shouldBe ExecutionState.COMPLETED
        }

        // ---- 异常上报（10100：串行双审核前后置闸 + C-6 重提） ----

        /**
         * BF-22（异常上报/10100）：上报审核（前置闸）驳回 → 待提交重建；处理审核（后置闸）驳回 →
         * 回问题处理重建——两闸去向不同逐臂断言，最终全程贯通。
         */
        test("异常上报双闸驳回各自去向") {
            val h = Harness(ir10100(), assignment = modelAssignment())
            h.start("WO-10100-0001")
            completeByNode(h, "WO-10100-0001", "submit", "alice")
            // 前置闸：上报审核驳回 → 待提交
            h.dispatcher.dispatch(FlowCommand.Reject(activeTask(h, "WO-10100-0001", "reportAudit").id, "submit", "材料不全", "alice"))
            h.store.root("WO-10100-0001").activityId shouldBe "submit"
            completeByNode(h, "WO-10100-0001", "submit", "alice")
            completeByNode(h, "WO-10100-0001", "reportAudit", "alice")
            completeByNode(h, "WO-10100-0001", "handle", "h1")
            // 后置闸：处理审核驳回 → 回问题处理（处置节点候选集 h1/h2）
            h.dispatcher.dispatch(FlowCommand.Reject(activeTask(h, "WO-10100-0001", "processAudit").id, "handle", "处置不彻底", "alice"))
            h.store.root("WO-10100-0001").activityId shouldBe "handle"
            completeByNode(h, "WO-10100-0001", "handle", "h1")
            completeByNode(h, "WO-10100-0001", "processAudit", "alice")
            h.store.root("WO-10100-0001").state shouldBe ExecutionState.COMPLETED
        }

        /**
         * BF-23/BF-36（10100 C-6）：在途实例作废（撤回）后——旧实例遗留任务办理拒 40966（迟到回调防御）、
         * 重新提交 = 新 businessKey 新实例独立推进；同键复建拒 40961（新单新键）。
         */
        test("异常上报重提新实例旧实例作废") {
            val h = Harness(ir10100(), assignment = modelAssignment())
            h.start("WO-10100-0101")
            completeByNode(h, "WO-10100-0101", "submit", "alice")
            val staleTask = activeTask(h, "WO-10100-0101", "reportAudit")
            h.dispatcher.dispatch(FlowCommand.Recall("WO-10100-0101", "重新提交作废旧实例", "alice"))
            h.store.root("WO-10100-0101").state shouldBe ExecutionState.TERMINATED
            assertCode(40966) { h.dispatcher.dispatch(FlowCommand.TaskComplete(staleTask.id, Vote.APPROVE, null, "alice", null)) }

            // 重提：新 businessKey 新实例；旧键不可复用
            h.start("WO-10100-0101-R2")
            h.store.root("WO-10100-0101-R2").activityId shouldBe "submit"
            assertCode(40961) { h.start("WO-10100-0101-R2") }
            h.store.root("WO-10100-0101").state shouldBe ExecutionState.TERMINATED
        }

        // ---- 计划性报备（60400：审核 + 会签双 MI 轴） ----

        /**
         * BF-29/BF-44（一网统管告警/60400）：审核人 MI → 会签人 MI 双轴依次 ALL 收敛；
         * 终态后重复提交拒 40966 且计数不虚增（实例终态保持）。
         */
        test("计划性报备双MI会签通过与重复提交不虚增") {
            val h = Harness(ir60400(), assignment = modelAssignment())
            h.start("WO-60400-0001")
            completeByNode(h, "WO-60400-0001", "reviewMi", "r1")
            h.store.root("WO-60400-0001").state shouldBe ExecutionState.RUNNING
            completeByNode(h, "WO-60400-0001", "reviewMi", "r2")
            activeTasks(h, "WO-60400-0001", "signMi").size shouldBe 2
            completeByNode(h, "WO-60400-0001", "signMi", "s1")
            h.store.root("WO-60400-0001").state shouldBe ExecutionState.RUNNING
            val s2 = activeTask(h, "WO-60400-0001", "signMi")
            completeByNode(h, "WO-60400-0001", "signMi", "s2")
            h.store.root("WO-60400-0001").state shouldBe ExecutionState.COMPLETED
            assertCode(40966) { h.dispatcher.dispatch(FlowCommand.TaskComplete(s2.id, Vote.APPROVE, null, "s2", null)) }
            h.store.root("WO-60400-0001").state shouldBe ExecutionState.COMPLETED
        }

        // ---- 三来工单（50100：A_PLUS 档或签 MI） ----

        /**
         * BF-31（三来工单/50100 a_plus0~3_reviewer_array）：或签 ANY 首拒后继续等待，首过后取消余票。
         */
        test("三来工单或签首过收敛") {
            val h = Harness(ir50100(), assignment = modelAssignment())
            h.start("WO-50100-0001")
            activeTasks(h, "WO-50100-0001", "plusMi").size shouldBe 4
            completeByNode(h, "WO-50100-0001", "plusMi", "p0", Vote.REJECT)
            (
                h.store
                    .tasksOf("WO-50100-0001")
                    .single { it.nodeKey == "plusMi" && it.vote == Vote.REJECT }
                    .vote
            ) shouldBe Vote.REJECT
            activeTasks(h, "WO-50100-0001", "plusMi").size shouldBe 3
            completeByNode(h, "WO-50100-0001", "plusMi", "p1", Vote.APPROVE)
            (h.store.tasksOf("WO-50100-0001").all { it.state.isFinal }).shouldBeTrue()
            h.publisher
                .types()
                .contains(FlowEventTypes.INSTANCE_COMPLETED)
                .shouldBeTrue()
        }

        // ---- 立项已签合同（05：三分支网关无默认出线——运行期形态反例） ----

        /**
         * BF-08（合同审批/05-立项已签合同：三分支网关无默认出线，原仓布尔空运行期 No outgoing sequence flow 卡死）：
         * 引擎侧兜底 = 无真臂无默认显式防御出口（50001），绝不静默卡死——发布期拦截面（V1）。
         */
        test("立项网关无真臂无默认显式防御") {
            val h =
                Harness(
                    irOf(
                        nodes =
                            listOf(
                                nodeOf("start", NodeType.START),
                                nodeOf("gwRoute", NodeType.EXCLUSIVE_GATEWAY),
                                nodeOf("planA", NodeType.USER_TASK),
                                nodeOf("end", NodeType.END),
                            ),
                        edges =
                            listOf(
                                edgeOf("e1", "start", "gwRoute"),
                                edgeOf("e2", "gwRoute", "planA", condition = conditionOf("\${routePlan == 'C'}")),
                                edgeOf("e3", "planA", "end"),
                            ),
                    ),
                )
            assertCode(50001) { h.start("HT-JY-0001") }
        }
    })

// ---- helpers ----

/** 按节点取当前活动任务（唯一——链级串行形态前提） */
private fun activeTask(
    h: Harness,
    businessKey: String,
    nodeKey: String,
) = activeTasks(h, businessKey, nodeKey).single()

private fun activeTasks(
    h: Harness,
    businessKey: String,
    nodeKey: String,
): List<TaskRow> =
    h.store.tasksOf(businessKey).filter {
        it.nodeKey == nodeKey &&
            !it.state.isFinal
    }

/** 串行 MI 段当前活动任务（保序断言用） */
private fun serialMiActive(
    h: Harness,
    businessKey: String,
    nodeKey: String,
): List<TaskRow> =
    h.store
        .instsOf(businessKey)
        .filter { it.activityId == nodeKey && it.parentInstId != null && it.state == ActivityInstState.ACTIVE }
        .mapNotNull { child -> h.store.tasksOf(businessKey).singleOrNull { it.activityInstId == child.id && !it.state.isFinal } }

/** 找到节点上属于该身份的活动任务并办结（缺省同意票；并行 MI 段按候选人定位） */
private fun completeByNode(
    h: Harness,
    businessKey: String,
    nodeKey: String,
    actor: String,
    vote: Vote = Vote.APPROVE,
) {
    val task =
        activeTasks(h, businessKey, nodeKey).first { it.assignee == actor || actor in it.candidateUsers }
    h.dispatcher.dispatch(FlowCommand.TaskComplete(task.id, vote, null, actor, null))
}

private fun assertCode(
    code: Int,
    block: () -> Unit,
) {
    val e = shouldThrow<KortexException> { block() }
    e.errorCode.code shouldBe code
}

/** 合同审批主链（01-经营合同：submit→deptLeader→legal→contractAdmin→bizDevMi*→mktMi*→gwCounter→[counterMi]→gwChair→[chairman]→uploadFinal→stamp→confirm→end）*/
private fun contractIr(
    counterCond: String,
    chairmanCond: String,
): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("submit", NodeType.USER_TASK, name = "发起人发起"),
                nodeOf("deptLeader", NodeType.USER_TASK, name = "部门负责人"),
                nodeOf("legal", NodeType.USER_TASK, name = "法务"),
                nodeOf("contractAdmin", NodeType.USER_TASK, name = "合同管理员"),
                nodeOf("bizDevMi", NodeType.MI_TASK, name = "经营发展部") {
                    copy(approval = ApprovalIr(ApprovalPolicyIr.ALL, sequential = true))
                },
                nodeOf("mktMi", NodeType.MI_TASK, name = "市场营销部") {
                    copy(approval = ApprovalIr(ApprovalPolicyIr.ALL, sequential = true))
                },
                nodeOf("gwCounter", NodeType.EXCLUSIVE_GATEWAY),
                nodeOf("counterMi", NodeType.MI_TASK, name = "会签人") { copy(approval = ApprovalIr(ApprovalPolicyIr.ALL)) },
                nodeOf("gwChair", NodeType.EXCLUSIVE_GATEWAY),
                nodeOf("chairman", NodeType.USER_TASK, name = "董事长"),
                nodeOf(
                    "stamp",
                    NodeType.USER_TASK,
                    name = "盖章",
                ) { copy(operations = OperationsIr(rejectToNodes = listOf("uploadFinal"))) },
                nodeOf("uploadFinal", NodeType.USER_TASK, name = "上传定稿"),
                nodeOf("confirm", NodeType.USER_TASK, name = "确认"),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e01", "start", "submit"),
                edgeOf("e02", "submit", "deptLeader"),
                edgeOf("e03", "deptLeader", "legal"),
                edgeOf("e04", "legal", "contractAdmin"),
                edgeOf("e05", "contractAdmin", "bizDevMi"),
                edgeOf("e06", "bizDevMi", "mktMi"),
                edgeOf("e07", "mktMi", "gwCounter"),
                edgeOf("e08", "gwCounter", "counterMi", condition = conditionOf(counterCond)),
                edgeOf("e09", "gwCounter", "gwChair", isDefault = true),
                edgeOf("e10", "counterMi", "gwChair"),
                edgeOf("e11", "gwChair", "chairman", condition = conditionOf(chairmanCond)),
                edgeOf("e12", "gwChair", "uploadFinal", isDefault = true),
                edgeOf("e13", "chairman", "uploadFinal"),
                edgeOf("e14", "uploadFinal", "stamp"),
                edgeOf("e15", "stamp", "confirm"),
                edgeOf("e16", "confirm", "end"),
            ),
    )

private fun contractAssignment() =
    FakeAssignment(
        byNode =
            mapOf(
                "bizDevMi" to listOf("d1", "d2", "d3"),
                "mktMi" to listOf("m1", "m2"),
                "counterMi" to listOf("c1", "c2"),
            ),
        default = listOf("alice"),
    )

/** 80100 水力模型告警链（dispatch→handle→review）*/
private fun ir80100(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("dispatch", NodeType.USER_TASK, name = "派单"),
                nodeOf("handle", NodeType.USER_TASK, name = "处置"),
                nodeOf("review", NodeType.USER_TASK, name = "审核"),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "dispatch"),
                edgeOf("e2", "dispatch", "handle"),
                edgeOf("e3", "handle", "review"),
                edgeOf("e4", "review", "end"),
            ),
    )

/** 60100 双硬条件链（fork→review1|review2|recheck→join）*/
private fun ir60100(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("fork", NodeType.PARALLEL_GATEWAY),
                nodeOf("review1", NodeType.USER_TASK, name = "审核人一"),
                nodeOf("review2", NodeType.USER_TASK, name = "审核人二"),
                nodeOf("recheck", NodeType.USER_TASK, name = "复查"),
                nodeOf("join", NodeType.PARALLEL_GATEWAY),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "fork"),
                edgeOf("e2", "fork", "review1"),
                edgeOf("e3", "fork", "review2"),
                edgeOf("e4", "fork", "recheck"),
                edgeOf("e5", "review1", "join"),
                edgeOf("e6", "review2", "join"),
                edgeOf("e7", "recheck", "join"),
                edgeOf("e8", "join", "end"),
            ),
    )

/** 90300 听漏分支链（gwLeak→[leakAudit→repairClaim→repairAudit|selfRepair]）*/
private fun ir90300(leakCond: String): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("gwLeak", NodeType.EXCLUSIVE_GATEWAY),
                nodeOf("leakAudit", NodeType.USER_TASK, name = "检漏审核"),
                nodeOf("repairClaim", NodeType.USER_TASK, name = "抢修接单"),
                nodeOf("repairAudit", NodeType.USER_TASK, name = "抢修审核"),
                nodeOf("selfRepair", NodeType.USER_TASK, name = "抢修反馈"),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "gwLeak"),
                edgeOf("e2", "gwLeak", "leakAudit", condition = conditionOf(leakCond)),
                edgeOf("e3", "gwLeak", "selfRepair", isDefault = true),
                edgeOf("e4", "leakAudit", "repairClaim"),
                edgeOf("e5", "repairClaim", "repairAudit"),
                edgeOf("e6", "repairAudit", "end"),
                edgeOf("e7", "selfRepair", "end"),
            ),
    )

private fun leakAssignment() =
    FakeAssignment(
        byNode = mapOf("repairClaim" to listOf("rp1")),
        default = listOf("alice"),
    )

/** 10100 异常上报双闸链（submit→reportAudit→handle→processAudit）*/
private fun ir10100(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("submit", NodeType.USER_TASK, name = "提交"),
                nodeOf("reportAudit", NodeType.USER_TASK, name = "上报审核"),
                nodeOf("handle", NodeType.USER_TASK, name = "问题处理"),
                nodeOf("processAudit", NodeType.USER_TASK, name = "处理审核"),
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "submit"),
                edgeOf("e2", "submit", "reportAudit"),
                edgeOf("e3", "reportAudit", "handle"),
                edgeOf("e4", "handle", "processAudit"),
                edgeOf("e5", "processAudit", "end"),
            ),
    )

/** 60400 双 MI 会签链（reviewMi[ALL]→signMi[ALL]）*/
private fun ir60400(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("reviewMi", NodeType.MI_TASK, name = "审核人") { copy(approval = ApprovalIr(ApprovalPolicyIr.ALL)) },
                nodeOf("signMi", NodeType.MI_TASK, name = "会签人") { copy(approval = ApprovalIr(ApprovalPolicyIr.ALL)) },
                nodeOf("end", NodeType.END),
            ),
        edges =
            listOf(
                edgeOf("e1", "start", "reviewMi"),
                edgeOf("e2", "reviewMi", "signMi"),
                edgeOf("e3", "signMi", "end"),
            ),
    )

/** 50100 或签链（A_PLUS 档压缩形：plusMi[ANY] 四人）*/
private fun ir50100(): ProcessIr =
    irOf(
        nodes =
            listOf(
                nodeOf("start", NodeType.START),
                nodeOf("plusMi", NodeType.MI_TASK, name = "加急审批") { copy(approval = ApprovalIr(ApprovalPolicyIr.ANY)) },
                nodeOf("end", NodeType.END),
            ),
        edges = listOf(edgeOf("e1", "start", "plusMi"), edgeOf("e2", "plusMi", "end")),
    )

private fun modelAssignment() =
    FakeAssignment(
        byNode =
            mapOf(
                "dispatch" to listOf("h1", "h2"),
                "handle" to listOf("h1", "h2"),
                "review" to listOf("r1"),
                "reviewMi" to listOf("r1", "r2"),
                "signMi" to listOf("s1", "s2"),
                "plusMi" to listOf("p0", "p1", "p2", "p3"),
            ),
        default = listOf("alice"),
    )
