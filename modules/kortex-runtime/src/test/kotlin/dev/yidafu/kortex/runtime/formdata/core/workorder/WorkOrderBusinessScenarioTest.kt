package dev.yidafu.kortex.runtime.formdata.core.workorder

import dev.yidafu.kortex.runtime.formdata.core.workorder.Guard.APPLICANT
import dev.yidafu.kortex.runtime.formdata.core.workorder.Guard.APPLICANT_OR_SUPERVISOR
import dev.yidafu.kortex.runtime.formdata.core.workorder.Guard.APPROVER_SET
import dev.yidafu.kortex.runtime.formdata.core.workorder.Guard.DISPATCH_RESULT_NON_EMPTY
import dev.yidafu.kortex.runtime.formdata.core.workorder.Guard.HANDLER_OR_POOL_MEMBER
import dev.yidafu.kortex.runtime.formdata.core.workorder.Guard.HANDLER_OR_SUPERVISOR
import dev.yidafu.kortex.runtime.formdata.core.workorder.Guard.REASON_REQUIRED
import dev.yidafu.kortex.runtime.formdata.core.workorder.Guard.TARGET_ACTIVE
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.ACCEPT
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.APPROVE
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.CANCEL
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.CLOSE
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.DISPATCH
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.REJECT
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.RETURN_TO_POOL
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.TRANSFER
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.WITHDRAW
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoCloseReason.APPROVAL_REJECTED
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoCloseReason.OTHER
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoCloseReason.RESOLVED
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoCloseReason.WITHDRAWN
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState.CANCELLED
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState.CLOSED
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState.PENDING_ACCEPT
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState.PENDING_APPROVAL
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState.PENDING_DISPATCH
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState.PROCESSING
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

/**
 * 工单状态机业务场景单测——以大工单中心真实业务链为素材，按「业务动作 → 六态迁移」
 * 的链级视角断言，覆盖高频四族（异常上报 10 码 / 营帐业务 7 码 / 一网统管·省厅·水力模型告警 12 码 /
 * 管网巡检 6 码）。
 *
 * 与 `RuntimePureLogicTest.WorkOrderStateMachineTest` 的分工：彼为**迁移表逐行矩阵**（12 行可解析 +
 * 非法组合 null + 终态零出边），本文为**业务场景链**（族级主链是否可贯通、驳回/撤回/转派/退回池的
 * 业务去向、副作用语义、守卫规格的业务含义、工作台按钮态），二者粒度不同、互不重复。
 *
 * 业务锚点：全局口径（业务状态词表 + 六态映射、C-1 中后置审批、E-1 建单即处理中、
 * E-2 分派形态）；各族的状态流转段与缺陷回归段。
 */
class WorkOrderBusinessScenarioTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ------------------------------------------------------------ helpers

        /** 单步迁移（迁移缺失即失败——业务链断言前提） */
        fun step(
            from: WoState,
            action: WoAction,
        ): WoTransition = withClue("迁移缺失：$from × $action") { WorkOrderStateMachine.resolve(from, action).shouldNotBeNull() }

        // ------------------------------------------------------------ 组一 族级主链

        /**
         * 高频四族主链贯通：业务链在同一张迁移表上闭合到「已关闭」，差异只在入口段——
         * 10100 异常上报带审批前置段（待审批起步）/ 80100 水力模型告警机器建单免审批（待派单起步）/
         * 20100 营帐抄表与 30100 管线巡检同为派单起步（E-1 建单即处理中的复合边由建单管线承载，
         * 不在本表，见类尾「口径缺口」注记）。
         */
        test("高频四族主链（审批起步与免审批起步两条入口）贯通至已关闭") {
            val chains =
                listOf(
                    FamilyChain("异常上报 10100", "异常上报 10100 状态流转段", PENDING_APPROVAL, listOf(APPROVE, DISPATCH, ACCEPT, CLOSE)),
                    FamilyChain("水力模型告警 80100", "水力模型告警 80100 状态流转段", PENDING_DISPATCH, listOf(DISPATCH, ACCEPT, CLOSE)),
                    FamilyChain("省厅告警 70100", "省厅告警 70100 状态流转段", PENDING_DISPATCH, listOf(DISPATCH, ACCEPT, CLOSE)),
                    FamilyChain("营帐抄表 20100", "营帐抄表 20100 状态流转段", PENDING_DISPATCH, listOf(DISPATCH, ACCEPT, CLOSE)),
                    FamilyChain("管线巡检 30100", "管线巡检 30100 状态流转段", PENDING_DISPATCH, listOf(DISPATCH, ACCEPT, CLOSE)),
                )

            chains.forEach { chain ->
                var current = chain.entry
                chain.actions.forEach { action ->
                    val step =
                        withClue("${chain.family}（${chain.anchor}）业务链中断：$current × $action 不在迁移表内") {
                            WorkOrderStateMachine.resolve(current, action).shouldNotBeNull()
                        }
                    current = step.to
                }
                withClue("${chain.family} 主链未闭合到已关闭") { current shouldBe CLOSED }
                WorkOrderStateMachine.isTerminal(current).shouldBe(true, "${chain.family} 办结后应处终态")
            }
        }

        /**
         * 主链副作用语义（迁移表副作用列，业务含义：派单落持有人 / 接单打首响时点 / 办结打完成
         * 时刻 + 关闭原因）：三处副作用分别只在 #6 派单、#7 接单、#10 关闭上置位，别处不得置位——
         * 否则「转派洗时效」（转派重打首响）或「取消记完成时间」（已取消不记完成时间）会静默发生。
         */
        test("主链三处副作用（落持有人·打首响·办结原因）逐条对位") {
            val dispatch = step(PENDING_DISPATCH, DISPATCH)
            dispatch.writesHolder.shouldBe(true, "派单必须写持有人（handler/pool + assigned_at）")
            dispatch.marksProcessingStart.shouldBe(false, "派单不得打首响时点")
            withClue("派单不是终态写") { dispatch.terminalReason.shouldBeNull() }

            val accept = step(PENDING_ACCEPT, ACCEPT)
            accept.marksProcessingStart.shouldBe(true, "接单打首响时点（R11-e 首响钟停表依据）")
            // 合取式只在全真时失败，两标志须各自可失败（迁移表 #7 两标志均取缺省 false）
            accept.writesHolder.shouldBe(false, "接单不写持有人（认领走 HANDLER_OR_POOL_MEMBER 守卫，不改 handler 列）")
            accept.clearsHandler.shouldBe(false, "接单不清 handler（清 handler 只属 #8 退回池）")

            val close = step(PROCESSING, CLOSE)
            withClue("办结缺省关闭原因 = RESOLVED（记完成时刻）") { close.terminalReason shouldBe RESOLVED }
            close.writesHolder.shouldBe(false, "办结不改持有人")

            // 取消/驳回/撤回三族终态写均有原因，且不记完成时刻语义（terminalReason 各归其位）
            step(PENDING_DISPATCH, CANCEL).terminalReason shouldBe OTHER
            step(PENDING_ACCEPT, CANCEL).terminalReason shouldBe OTHER
            step(PROCESSING, CANCEL).terminalReason shouldBe OTHER
        }

        // ------------------------------------------------------------ 组二 审批段与前置闸

        /**
         * 前置审批驳回落终态（10100 上报审核 / 合同族审批段同构）：驳回不是「退回待提交」而是工单终态
         * 已取消 + 关闭原因 APPROVAL_REJECTED；重提走新单新实例（C-6 旧实例作废），旧单在状态机面
         * 零出边——旧实例后续命令一律非法迁移。
         */
        test("审批驳回落已取消且旧单不可复活") {
            val rejected = step(PENDING_APPROVAL, REJECT)
            rejected.to shouldBe CANCELLED
            rejected.terminalReason shouldBe APPROVAL_REJECTED

            // 重提 = 新单（C-6）：被驳工单不可回到待审批，也不可越权派单
            WoAction.entries.forEach { action ->
                withClue("已取消单据不得再执行 $action") { WorkOrderStateMachine.resolve(CANCELLED, action).shouldBeNull() }
            }
        }

        /**
         * 申请人撤回（10100 / 告警族申请人撤回）：仅「待审批」段可撤，落已取消 + WITHDRAWN；
         * 审批通过进入待派单后撤回即越权动作——业务上必须走取消（须填原因、主管可执行）。
         */
        test("撤回落已取消且审批通过后不可撤回") {
            val withdrawn = step(PENDING_APPROVAL, WITHDRAW)
            withdrawn.to shouldBe CANCELLED
            withdrawn.terminalReason shouldBe WITHDRAWN
            withClue("撤回守卫 = 仅申请人") { withdrawn.guards shouldBe listOf(APPLICANT) }

            withClue("待派单不可撤回，应走取消") { WorkOrderStateMachine.resolve(PENDING_DISPATCH, WITHDRAW).shouldBeNull() }
            withClue("处理中不可撤回，应走取消") { WorkOrderStateMachine.resolve(PROCESSING, WITHDRAW).shouldBeNull() }
        }

        /**
         * 「待审批」是纯入口态（无入边）：建单分流唯一决定六态入口——带审批绑定（approvalKey 非空）进
         * 待审批，机器免审批族（60100/70100/80100 告警、20100 营帐批量、30100 巡检调度）直落待派单。
         * 本断言防「运行期把在途工单打回待审批」这类绕开审批闸的改道。
         */
        test("待审批态无入边是唯一审批入口") {
            WorkOrderStateMachine.transitions
                .none { it.to == PENDING_APPROVAL }
                .shouldBe(true, "待审批不得由任何迁移进入（入口只由建单分流决定）")
            withClue("待审批段可执行动作 = 审批通过 / 审批驳回 / 申请人撤回") {
                WorkOrderStateMachine.availableActions(PENDING_APPROVAL) shouldBe listOf(APPROVE, REJECT, WITHDRAW)
            }
        }

        /**
         * 中后置审批不扩六态（C-1 裁定）：处置审核 / 办结审核 / 终止审批由独立审批实例承载、事件驱动
         * 回写工单——工单侧保持处理中，**不存在**「审核中」态，也不允许审核结论直接落 REJECT/WITHDRAW
         * 终态。审核驳回的业务去向 = 退回处理人重处理（流程回边），不是工单取消。
         */
        test("中后置审批驳回不直落工单终态") {
            withClue("处理中 × 审批驳回 = 表外（驳回归流程回边）") { WorkOrderStateMachine.resolve(PROCESSING, REJECT).shouldBeNull() }
            withClue("处理中 × 撤回 = 表外（撤回属前置段）") { WorkOrderStateMachine.resolve(PROCESSING, WITHDRAW).shouldBeNull() }
            withClue("待接单无审批段，不存在驳回") { WorkOrderStateMachine.resolve(PENDING_ACCEPT, REJECT).shouldBeNull() }
            withClue("待接单无审批段，不存在通过") { WorkOrderStateMachine.resolve(PENDING_ACCEPT, APPROVE).shouldBeNull() }

            // C-1 事件驱动的四个落点均在「处理中」出边内：关闭 / 取消 / 转派换人（打回重处理走流程回边）
            WorkOrderStateMachine.availableActions(PROCESSING) shouldBe listOf(TRANSFER, CLOSE, CANCEL)
        }

        // ------------------------------------------------------------ 组三 派单接单与改派

        /**
         * 组抢单 / 派多接一（60100 组抢单、80100 派多接一）：待接单只放行一次接单——首个接单者
         * 使工单进处理中，其后再接单（他人或本人重复提交）为表外动作，服务层收 40901；接单后也不得
         * 再派单（派单只从待派单出）。
         */
        test("待接单只放行一次接单且接单后不可再派单") {
            step(PENDING_ACCEPT, ACCEPT).to shouldBe PROCESSING
            withClue("首接锁定：处理中不得再被接单") { WorkOrderStateMachine.resolve(PROCESSING, ACCEPT).shouldBeNull() }
            withClue("处理中不得重复派单（改人走转派）") { WorkOrderStateMachine.resolve(PROCESSING, DISPATCH).shouldBeNull() }
            withClue("接单守卫 = 处理人本人或池成员认领") { step(PENDING_ACCEPT, ACCEPT).guards shouldBe listOf(HANDLER_OR_POOL_MEMBER) }
        }

        /**
         * 转派双源（10100 候选组待办改派 / 30100 巡检改派 / 80100 转派回待接单）：待接单与处理中两条源边
         * 均回到待接单并重写持有人，且必带转派原因 + 目标在职校验；转派后链路仍可接单办结（不让改派把
         * 工单卡死）。
         */
        test("转派双源回待接单并重写持有人") {
            val fromAccept = step(PENDING_ACCEPT, TRANSFER)
            val fromProcessing = step(PROCESSING, TRANSFER)
            fromAccept.to shouldBe PENDING_ACCEPT
            withClue("处理中转派换人回待接单（BF-15 口径）") { fromProcessing.to shouldBe PENDING_ACCEPT }

            listOf(fromAccept, fromProcessing).forEach { transition ->
                transition.writesHolder.shouldBe(true, "转派必须重写持有人")
                withClue("转派守卫 = 处理人/主管执行 + 原因必填 + 目标在职") {
                    transition.guards shouldBe listOf(HANDLER_OR_SUPERVISOR, REASON_REQUIRED, TARGET_ACTIVE)
                }
                transition.marksProcessingStart.shouldBe(false, "转派不得重置首响时点（防转派洗时效）")
            }

            // 转派后仍可走完：待接单 → 接单 → 办结
            var current = fromProcessing.to
            listOf(ACCEPT, CLOSE).forEach { action ->
                current =
                    withClue("转派后链路中断：$current × $action") { WorkOrderStateMachine.resolve(current, action).shouldNotBeNull() }.to
            }
            current shouldBe CLOSED
        }

        /**
         * 退回池（30100 巡检改派 / 10100 候选组无人接手）：清空处理人保留池、回待派单，须填原因且仅
         * 处理人/主管可执行；回到待派单后可再次派单与认领（改派闭环）。处理中不得退回池——在办工单
         * 离手须走转派，避免「无主在办」。
         */
        test("退回池清处理人回待派单并可再派") {
            val returned = step(PENDING_ACCEPT, RETURN_TO_POOL)
            returned.to shouldBe PENDING_DISPATCH
            returned.clearsHandler.shouldBe(true, "退回池须清 handler 留 pool")
            returned.guards shouldBe listOf(HANDLER_OR_SUPERVISOR, REASON_REQUIRED)

            withClue("处理中不可退回池，应走转派") { WorkOrderStateMachine.resolve(PROCESSING, RETURN_TO_POOL).shouldBeNull() }

            // 再派 → 再认领：改派循环不破坏链
            var current = returned.to
            listOf(DISPATCH, ACCEPT, CLOSE).forEach { action ->
                current =
                    withClue("改派后链路中断：$current × $action") { WorkOrderStateMachine.resolve(current, action).shouldNotBeNull() }.to
            }
            current shouldBe CLOSED
        }

        // ------------------------------------------------------------ 组四 取消与终态封闭

        /**
         * 取消三源与终态封闭（终止一期口径 A-8a：终止 = 直接置已取消 + 原因留痕）：待派单 /
         * 待接单 / 处理中三源均可取消，关闭原因缺省 OTHER；前两态要求申请人或主管，处理中要求处理人/主管
         * （在办工单不能被旁人撤单）。已关闭与已取消零出边，不可撤销、不可重开（C-4 终态不可逆）。
         */
        test("取消三源均落已取消且终态零出边") {
            listOf(PENDING_DISPATCH, PENDING_ACCEPT).forEach { from ->
                val cancelled = step(from, CANCEL)
                cancelled.to shouldBe CANCELLED
                withClue("取消关闭原因缺省 OTHER（终止缘由由命令 reason 记录）") { cancelled.terminalReason shouldBe OTHER }
                withClue("取消须申请人/主管 + 原因必填") {
                    cancelled.guards shouldBe listOf(APPLICANT_OR_SUPERVISOR, REASON_REQUIRED)
                }
            }
            val fromProcessing = step(PROCESSING, CANCEL)
            withClue("处理中撤单须处理人/主管") { fromProcessing.guards shouldBe listOf(HANDLER_OR_SUPERVISOR, REASON_REQUIRED) }

            listOf(CLOSED, CANCELLED).forEach { terminal ->
                WoAction.entries.forEach { action ->
                    withClue("$terminal 为终态，不得执行 $action") { WorkOrderStateMachine.resolve(terminal, action).shouldBeNull() }
                }
                WorkOrderStateMachine.availableActions(terminal).isEmpty().shouldBe(true, "$terminal 无按钮态")
            }
        }

        /**
         * 越级办结与越级派单（00-原系统「可建出已完成单、可从完成回退」缺陷回归）：
         * 办结只从处理中出（待审批 / 待派单 / 待接单直接办结一律非法），派单只从待派单出
         * （待审批未过闸不得派单，待接单已派过不得再派）。
         */
        test("越级办结与越级派单一律拒绝") {
            listOf(PENDING_APPROVAL, PENDING_DISPATCH, PENDING_ACCEPT).forEach { from ->
                withClue("$from 不可直接办结（须先接单在办）") { WorkOrderStateMachine.resolve(from, CLOSE).shouldBeNull() }
            }
            withClue("审批未过闸不得派单") { WorkOrderStateMachine.resolve(PENDING_APPROVAL, DISPATCH).shouldBeNull() }
            withClue("待接单已派过，不得重复派单") { WorkOrderStateMachine.resolve(PENDING_ACCEPT, DISPATCH).shouldBeNull() }
        }

        // ------------------------------------------------------------ 组五 裁定面与工作台

        /**
         * 六态封闭集（新增态 = 契约 + 前端 + 统计口径同步变更，走评审）：业务状态词表的「超期未完成」
         * 不设态（A-9 统一超期扫描只打标不改状态）、「审核中」不设态（C-1 独立审批实例）、「已终止」
         * 不设态（A-8a 归入已取消 + 关闭原因）、「待提交」草稿不设态（建单前不落工单行）。
         */
        test("六态封闭集不含超期审核中终止草稿") {
            withClue("六态封闭集（PENDING_APPROVAL/PENDING_DISPATCH/PENDING_ACCEPT/PROCESSING/CLOSED/CANCELLED）") {
                WoState.entries.map { it.name } shouldBe
                    listOf("PENDING_APPROVAL", "PENDING_DISPATCH", "PENDING_ACCEPT", "PROCESSING", "CLOSED", "CANCELLED")
            }
            listOf("OVERDUE", "REVIEW", "AUDIT", "TERMINATED", "DRAFT").forEach { forbidden ->
                WoState.entries
                    .none { it.name.contains(forbidden) }
                    .shouldBe(true, "不得引入 $forbidden 态（A-9 / C-1 / A-8a 裁定为标记或独立审批实例）")
            }
            // A-9「超期不阻断办结」登记：状态机面无超期入参（resolve(from, action) 两参），本面无从鉴别该裁定；
            // 该口径由命令面承载（SLA 打标与命令校验链无耦合），纯状态机断言不在此装饰性重复。
        }

        /**
         * 工作台按钮态（availableActions 即命令面提示 / 前端按钮态来源）：逐态断言可执行动作集与顺序——
         * 顺序 = 迁移表声明顺序，前端按此渲染按钮；终态恒空（详情页只读）。
         */
        test("六态可用动作集与工作台按钮态一致") {
            val expected =
                mapOf(
                    PENDING_APPROVAL to listOf(APPROVE, REJECT, WITHDRAW),
                    PENDING_DISPATCH to listOf(DISPATCH, CANCEL),
                    PENDING_ACCEPT to listOf(ACCEPT, RETURN_TO_POOL, TRANSFER, CANCEL),
                    PROCESSING to listOf(TRANSFER, CLOSE, CANCEL),
                    CLOSED to emptyList(),
                    CANCELLED to emptyList(),
                )
            expected.forEach { (state, actions) ->
                withClue("$state 可用动作集不符") { WorkOrderStateMachine.availableActions(state) shouldBe actions }
            }
        }

        /**
         * 守卫规格即业务规则（guard 列的业务含义逐条落地）：派单须有分派结果且目标在职、
         * 审批通过须在审批人集内、办结须处理人/主管、退回池与转派须说明原因。此处断言规格本身；
         * 运行期判定（40302/42201）由命令服务承 RuntimeFormdataIT。
         */
        test("守卫规格逐条对应业务规则") {
            step(PENDING_APPROVAL, APPROVE).guards shouldBe listOf(APPROVER_SET)
            withClue("派单须结果非空 + 目标在职") {
                step(PENDING_DISPATCH, DISPATCH).guards shouldBe listOf(DISPATCH_RESULT_NON_EMPTY, TARGET_ACTIVE)
            }
            withClue("办结须处理人/主管") { step(PROCESSING, CLOSE).guards shouldBe listOf(HANDLER_OR_SUPERVISOR) }
            step(PENDING_ACCEPT, RETURN_TO_POOL).guards shouldBe listOf(HANDLER_OR_SUPERVISOR, REASON_REQUIRED)
            step(PENDING_DISPATCH, CANCEL).guards shouldBe listOf(APPLICANT_OR_SUPERVISOR, REASON_REQUIRED)
            step(PENDING_APPROVAL, WITHDRAW).guards shouldBe listOf(APPLICANT)
        }

        // ------------------------------------------------------------ 口径缺口（不入断言，供后续批次核）

        /*
         * 1. E-1「建单即处理中」（00-：营帐 20100–20400 批量派单 / 30400 冲洗计划 / 30500
         *    阀门打包 / 30600 检漏任务池）要求迁移表扩一条受控边「带指定处理人的建单 → 处理中」；
         *    当前 `transitions` 12 行内无该边（CREATE 不进命令面，注释已说明），故本文只断言
         *    「派单起步 → 接单 → 办结」的入口段，复合命令落地后在此补一条链断言。
         * 2. A-10 四初值状态映射（20100：0/1/2/3·99 → 六态）当前由建单管线（DocumentSubmitService
         *    approvalBound 分流）承载、无独立映射函数，纯单测无锚点，待映射抽为纯函数后补表驱动用例。
         */
    })

/** 族级主链素材（用例内的局部载体——Kotest 用例体为 lambda，局部 data class 不可用，移文件级 private） */
private data class FamilyChain(
    val family: String,
    val anchor: String,
    val entry: WoState,
    val actions: List<WoAction>,
)
