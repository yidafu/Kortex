package dev.yidafu.kortex.flow.core

import dev.yidafu.kortex.common.api.KortexException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MicroProbeTest {
    @Test
    fun `requireTask 微探针`() {
        val h = Harness(linearIr())
        h.start()
        val aggregate =
            dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate(
                h.store.loadInstance("BK-1"),
                TestRowIds(),
            )
        val ctx =
            dev.yidafu.kortex.flow.core.kernel.command.CommandContext(
                dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                    .Claim(9999, "alice", null),
                h.ir,
                1,
                aggregate,
                h.deps,
            )
        val e =
            assertFailsWith<KortexException> {
                dev.yidafu.kortex.flow.core.kernel.command.handlers.MsgProbe
                    .call(ctx, 9999)
            }
        println("PROBE-MESSAGE=" + e.message)
        assertEquals(50001, e.errorCode.code)
        val row =
            dev.yidafu.kortex.flow.core.kernel.command.handlers.ProbeBridge
                .callTask(
                    ctx,
                    h.store
                        .instance("BK-1")
                        .tasks.keys
                        .first(),
                )
        assertEquals(
            h.store
                .instance("BK-1")
                .tasks.keys
                .single(),
            row.id,
        )
    }
}
