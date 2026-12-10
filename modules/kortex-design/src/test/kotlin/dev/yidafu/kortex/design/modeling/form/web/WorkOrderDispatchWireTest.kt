package dev.yidafu.kortex.design.modeling.form.web

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.WorkOrderDispatchRequest
import dev.yidafu.kortex.design.api.WorkOrderDispatchResponse
import dev.yidafu.kortex.design.modeling.form.web.mapper.toWire
import dev.yidafu.kortex.flow.api.NodeRuleRef
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.MissingFieldException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject

class WorkOrderDispatchWireTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("clearing requires explicit null and echoes it with new version") {
            val json = KJson.default
            val clear = json.decodeFromString<WorkOrderDispatchRequest>("""{"versionNo":3,"spec":null}""")
            clear shouldBe WorkOrderDispatchRequest(3, JsonNull)
            // 缺键臂（与上一行「显式 null」相对）：类型钉 = MissingFieldException（缺 key 这一形态本身，
            // kotlinx.serialization 1.12 实测 message "Field 'spec' is required … at path: $"）。
            // 本缝无平台错误码面（40001 BAD_REQUEST 是 MVC 层 GlobalExceptionHandler 的事，不属本契约），
            // 故判别面 = 异常子型 + 缺哪个键的 message，不写宽松到不会红的类型钉。
            val missing =
                shouldThrow<MissingFieldException> {
                    json.decodeFromString<WorkOrderDispatchRequest>("""{"versionNo":3}""")
                }
            missing.message!! shouldContain "Field 'spec'"
            val encoded = json.encodeToString(WorkOrderDispatchResponse(4, JsonNull))
            json.parseToJsonElement(encoded) shouldBe json.parseToJsonElement("""{"versionNo":4,"spec":null}""")
        }

        test("release wire exposes the four pinned rule attributes without a node key") {
            val wire = NodeRuleRef("ff-wo:form", 2, "RR", listOf("DISPATCH_CENTER")).toWire()
            val json = KJson.default
            json.parseToJsonElement(json.encodeToString(wire)).jsonObject.keys shouldBe
                setOf("ruleKey", "ruleVersion", "multiPersonStrategy", "fallbackChain")
        }
    })
