package dev.yidafu.kortex.message.rule.domain.table

import dev.yidafu.kortex.message.api.RecipientRuleDef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlinx.serialization.SerializationException

/*
 * 接收人规则载体单测（§2.5.9 七分支 wire 判别往返；坏行容错装载语义的解码失败面）。
 */
class RecipientRulesCarrierTest {
    @Test
    fun `七分支编解码往返保真`() {
        val defs =
            listOf(
                RecipientRuleDef.Initiator,
                RecipientRuleDef.FixedUsers(listOf("alice", "bob")),
                RecipientRuleDef.TaskAssignee,
                RecipientRuleDef.TaskCandidates,
                RecipientRuleDef.DispatchResult("handler"),
                RecipientRuleDef.OrgRole("org-a", "role-b"),
                RecipientRuleDef.Expression("function evaluate(ctx){ return [ctx.initiator] }"),
            )
        val round = RecipientRulesCarrier.deserialize(RecipientRulesCarrier.serialize(defs))
        assertEquals(defs, round)
        assertEquals(7, round.size)
        val dispatch = assertIs<RecipientRuleDef.DispatchResult>(round[4])
        assertEquals("handler", dispatch.roleKey)
    }

    @Test
    fun `wire 判别键小写蛇形——JSON 字面量形态锁定`() {
        val round =
            RecipientRulesCarrier.deserialize(
                """[{"type":"initiator"},{"type":"fixed_users","users":["a"]},{"type":"dispatch_result","roleKey":"cc"}]""",
            )
        assertEquals(3, round.size)
        assertIs<RecipientRuleDef.FixedUsers>(round[1])
        assertEquals(RecipientRuleDef.Initiator, round[0])
    }

    @Test
    fun `未知判别键解码抛 SerializationException（坏行容错装载跳行面）`() {
        assertFailsWith<SerializationException> { RecipientRulesCarrier.deserialize("""[{"type":"unknown"}]""") }
        assertFailsWith<SerializationException> { RecipientRulesCarrier.deserialize("not-json") }
    }
}
