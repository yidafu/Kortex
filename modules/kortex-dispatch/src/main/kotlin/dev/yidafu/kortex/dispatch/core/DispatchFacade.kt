package dev.yidafu.kortex.dispatch.core

import dev.yidafu.kortex.dispatch.api.AbnormalKind
import dev.yidafu.kortex.dispatch.api.AbnormalMark
import dev.yidafu.kortex.dispatch.api.DispatchConfigSource
import dev.yidafu.kortex.dispatch.api.DispatchOutcome
import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterStepTrace
import dev.yidafu.kortex.dispatch.infra.DispatchExecutor
import dev.yidafu.kortex.dispatch.pipeline.core.BindingResolution
import dev.yidafu.kortex.dispatch.pipeline.core.DispatchContext
import dev.yidafu.kortex.dispatch.pipeline.core.DispatchPipeline
import dev.yidafu.kortex.dispatch.pipeline.core.FallbackResult
import dev.yidafu.kortex.dispatch.pipeline.core.PipelineResult
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.min
import org.springframework.stereotype.Component

/*
 * 进程内唯一入口（Facade 主入口）：命令线程 Future.get(总预算) + cancel(true)
 * 总预算 = 策略预算 + 解析余量 500ms，钳 ≤3s（DispatchFacade.kt:150-160 预算语义原仓不变）。
 * VT per-task 执行器承载 worker 段（ContextCapture 显式装饰）。失败语义：超时/异常 =
 * 降级空产物收口（RULE_TIMEOUT/RULE_ERROR）——不向命令事务传播（PRD 硬约束 3）。
 */

@Component
class DispatchFacade(
    private val pipeline: DispatchPipeline,
    private val executor: DispatchExecutor,
    private val configSource: DispatchConfigSource,
) : DispatchPipelineApi {
    override fun resolve(trigger: DispatchTrigger): DispatchOutcome {
        val ctx = DispatchContext.of(trigger) // 步 0：组装（坐标归一在触发方；dispatchTime 缺省当前）
        val future = executor.submit { pipeline.runInternal(ctx) } // 步 1：VT 提交 + 上下文捕获装饰
        val result =
            try {
                future.get(totalBudgetMs(trigger.candidateOnly), TimeUnit.MILLISECONDS)
            } catch (ex: TimeoutException) {
                future.cancel(true) // 中断 worker 段——单次不重试，降级路径照常留痕
                ctx.note("预算超时中断：${ex.message}")
                ctx.abnormal =
                    AbnormalMark(
                        AbnormalKind.TIMEOUT,
                        FallbackReason.RULE_TIMEOUT.name,
                    )
                emptyLike(ctx, FallbackReason.RULE_TIMEOUT.name)
            } catch (ex: Exception) {
                ctx.note("管道异常收口：${ex.message}") // 总 catch（PRD 硬约束 3）——异常面进留痕不丢
                ctx.abnormal =
                    AbnormalMark(
                        AbnormalKind.ERROR,
                        FallbackReason.RULE_ERROR.name,
                    )
                emptyLike(ctx, FallbackReason.RULE_ERROR.name)
            }
        // 步 9–11（命令线程 / 调用方事务上下文）：收口件自身的失败面已按档分流
        // （candidateOnly 决策行同事务失败上抛；shortTx 路径降级 + 写回失败只注记），
        // 故此处不再套总 catch——否则会对已中止事务二次收口，真实原因被掩盖。
        return pipeline.applyOutcome(ctx, result)
    }

    /**
     * 总预算 = 策略预算 + 解析余量 500ms，钳 ≤3s；候选直取档（candidateOnly——挂在调用方
     * 命令事务上）独立 500ms 钳，不随策略预算放大锁持有面。
     */
    internal fun totalBudgetMs(candidateOnly: Boolean): Long =
        if (candidateOnly) {
            min(configSource.candidateBudgetMs(), MAX_BUDGET_MS)
        } else {
            min(configSource.ruleBudgetMs() + RESOLUTION_MARGIN_MS, MAX_BUDGET_MS)
        }

    /** 空产物（超时/异常收口——人员结果照常组装：空候选 + fallback 注记 + degraded） */
    private fun emptyLike(
        ctx: DispatchContext,
        reason: String,
    ): PipelineResult =
        ctx.let {
            PipelineResult(
                finalKeys = emptyList(),
                resolution =
                    BindingResolution(
                        keys = emptyList(),
                        hitChain = emptyList(),
                        combineMode = null,
                        hitRules = emptyList(),
                    ),
                safetyTrace =
                    FilterStepTrace(
                        dimension = "pipeline",
                        keptCount = 0,
                        note = reason,
                    ),
                fallback =
                    FallbackResult(
                        level = null,
                        keys = emptyList(),
                        reason = reason,
                    ),
                strategyType = "RULE",
                multiPersonStrategy = null,
                candidatesProfile = emptyList(),
                writeBack = null,
                durationMs = 0,
            )
        }

    companion object {
        const val RESOLUTION_MARGIN_MS = 500L
        const val MAX_BUDGET_MS = 3_000L
    }
}
