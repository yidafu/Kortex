package dev.yidafu.kortex.message.rule.domain.table

import dev.yidafu.kortex.message.api.RecipientRuleDef
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.SerializationException

/*
 * 接收人规则载体单测（七分支 wire 判别往返；坏行容错装载语义的解码失败面）。
 */
class RecipientRulesCarrierTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("七分支编解码往返保真") {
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
            round shouldBe defs
            round shouldHaveSize 7
            val dispatch = round[4].shouldBeInstanceOf<RecipientRuleDef.DispatchResult>()
            dispatch.roleKey shouldBe "handler"
        }

        test("wire 判别键小写蛇形——JSON 字面量形态锁定") {
            val round =
                RecipientRulesCarrier.deserialize(
                    """[{"type":"initiator"},{"type":"fixed_users","users":["a"]},{"type":"dispatch_result","roleKey":"cc"}]""",
                )
            round shouldHaveSize 3
            round[1].shouldBeInstanceOf<RecipientRuleDef.FixedUsers>()
            round[0] shouldBe RecipientRuleDef.Initiator
        }

        test("未知判别键解码抛 SerializationException（坏行容错装载跳行面）") {
            // 消费者按「解码是否抛」分流而非按文案（ActiveRuleCache.kt:32-36 逐行 runCatching + WARN），
            // 故类型即语义成立；此处只额外钉「抛点确为该判别值 / 该结构坏行」，不钉 kotlinx 内部措辞
            val unknownDiscriminator =
                shouldThrow<SerializationException> { RecipientRulesCarrier.deserialize("""[{"type":"unknown"}]""") }
            withClue("须回显被拒判别值，实际：${unknownDiscriminator.message}") {
                unknownDiscriminator.message.orEmpty().shouldContain("unknown")
            }
            // 结构坏行臂：文案纯出自 kotlinx 解析器（生产侧无文案源），钉措辞 = 把测试钉在库版本上
            // → 该臂只钉类型（类型即语义），kover 与跳行容错面均由「是否抛 SerializationException」判别
            shouldThrow<SerializationException> { RecipientRulesCarrier.deserialize("not-json") }
        }
    })
