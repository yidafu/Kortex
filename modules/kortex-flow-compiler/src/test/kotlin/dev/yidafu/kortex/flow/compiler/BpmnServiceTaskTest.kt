package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskFailureModeIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/** T1 serviceTask 编译面（解析收录 + typed 映射 + V3 静态值域六规则）*/
internal class BpmnServiceTaskTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun linearServiceTask(vararg ext: String): String =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    serviceTask("svc", name = "notify", ext = ext.joinToString(""))
                    end("e")
                    flow("f1", "s", "svc")
                    flow("f2", "svc", "e")
                }.build()

        test("SPI noop 收录与 typed 映射") {
            val outcome = compileXml(linearServiceTask(Kx.SERVICE_SPI_NOOP))
            withClue("rules=${outcome.rules()}") { outcome.success.shouldBeTrue() }
            val node = outcome.ir!!.nodes.first { it.key == "svc" }
            node.type shouldBe NodeType.SERVICE_TASK
            val st: ServiceTaskIr = requireNotNull(node.serviceTask)
            st.carrier shouldBe ServiceTaskCarrierIr.SPI
            st.spiTypeKey shouldBe "noop"
            st.method shouldBe "POST"
            st.timeoutMs shouldBe 3000
            st.retryCount shouldBe 0
            st.failureMode shouldBe ServiceTaskFailureModeIr.CONTINUE
            st.url.shouldBeNull()
            st.requestMapping.shouldBeNull()
        }

        test("HTTP 全属性映射") {
            val outcome = compileXml(linearServiceTask(Kx.SERVICE_HTTP))
            withClue("rules=${outcome.rules()}") { outcome.success.shouldBeTrue() }
            val st: ServiceTaskIr =
                requireNotNull(
                    outcome.ir!!
                        .nodes
                        .first { it.key == "svc" }
                        .serviceTask,
                )
            st.carrier shouldBe ServiceTaskCarrierIr.HTTP
            st.url shouldBe "http://127.0.0.1:1/hook"
            st.method shouldBe "PUT"
            st.timeoutMs shouldBe 500
            st.retryCount shouldBe 1
            st.requestMapping shouldBe """{"k":"v"}"""
            st.responseMapping shouldBe "{}"
        }

        test("无扩展 = 缺省 SPI 携行面 + SPI_KEY 拦发布") {
            val outcome = compileXml(linearServiceTask())
            outcome.hasRule("V3_SERVICE_TASK_SPI_KEY").shouldBeTrue()
            outcome.errorRules() shouldBe listOf("V3_SERVICE_TASK_SPI_KEY")
            outcome.ir.shouldBeNull()
        }

        test("保存档双档降级（V3 静态值域随 saveMode 降 WARNING）") {
            val outcome = compileXml(linearServiceTask(), saveMode = true)
            withClue("保存档 WARNING 不拦草稿") { outcome.success.shouldBeTrue() }
            outcome.issues.map { it.rule } shouldBe listOf("V3_SERVICE_TASK_SPI_KEY")
            outcome.issues
                .single()
                .level.name shouldBe "WARNING"
        }

        test("carrier 值域外") {
            val ext = "<kortex:serviceTask carrier=\"MQ\" spiTypeKey=\"noop\"/>"
            val outcome = compileXml(linearServiceTask(ext))
            outcome.hasRule("V3_SERVICE_TASK_CARRIER").shouldBeTrue()
            // 发布档 ERROR 拦截；容错缺省（SPI 落 IR）只在保存档降级后生效
            outcome.errorRules() shouldBe listOf("V3_SERVICE_TASK_CARRIER")
            outcome.ir.shouldBeNull()
            val saved = compileXml(linearServiceTask(ext), saveMode = true)
            withClue("保存档降 WARNING 落缺省 SPI") { saved.success.shouldBeTrue() }
            saved.ir!!
                .nodes
                .first { it.key == "svc" }
                .serviceTask!!
                .carrier shouldBe ServiceTaskCarrierIr.SPI
        }

        test("HTTP 缺 url") {
            val ext = "<kortex:serviceTask carrier=\"HTTP\"/>"
            val outcome = compileXml(linearServiceTask(ext))
            outcome.hasRule("V3_SERVICE_TASK_HTTP_URL").shouldBeTrue()
            outcome.errorRules() shouldBe listOf("V3_SERVICE_TASK_HTTP_URL")
        }

        test("timeoutMs 非法与非正两支") {
            val bad = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" timeoutMs=\"abc\"/>"))
            bad.hasRule("V3_SERVICE_TASK_TIMEOUT").shouldBeTrue()
            val zero = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" timeoutMs=\"0\"/>"))
            zero.hasRule("V3_SERVICE_TASK_TIMEOUT").shouldBeTrue()
        }

        test("retryCount 值域 0–10（负数 非整数 超上界三拦，边界 10 合法）") {
            val negative = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" retryCount=\"-1\"/>"))
            negative.hasRule("V3_SERVICE_TASK_RETRY").shouldBeTrue()
            val text = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" retryCount=\"x\"/>"))
            text.hasRule("V3_SERVICE_TASK_RETRY").shouldBeTrue()
            // 上界闸（评审 F6——命令事务内同步重试，防单命令串行万级 HTTP）
            val over = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" retryCount=\"11\"/>"))
            over.hasRule("V3_SERVICE_TASK_RETRY").shouldBeTrue()
            val boundary = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" retryCount=\"10\"/>"))
            withClue("rules=${boundary.rules()}") { boundary.hasRule("V3_SERVICE_TASK_RETRY").shouldBeFalse() }
            boundary.success.shouldBeTrue()
        }

        test("failureMode 值域外与 ROUTE 随错误边界批拦（两支同规则）") {
            val route = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" failureMode=\"ROUTE\"/>"))
            route.hasRule("V3_SERVICE_TASK_FAILURE_MODE").shouldBeTrue()
            val garbage = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" failureMode=\"SILENT\"/>"))
            garbage.hasRule("V3_SERVICE_TASK_FAILURE_MODE").shouldBeTrue()
        }

        test("failureMode 显式 CONTINUE 合法落 IR") {
            val outcome =
                compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" failureMode=\"CONTINUE\"/>"))
            withClue("rules=${outcome.rules()}") { outcome.success.shouldBeTrue() }
            outcome.ir!!
                .nodes
                .first { it.key == "svc" }
                .serviceTask!!
                .failureMode shouldBe ServiceTaskFailureModeIr.CONTINUE
        }

        test("空串属性容错——blank spiTypeKey 与 url 与 method 逐一") {
            val blankKey = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"\"/>"))
            withClue("blank = 缺席口径") { blankKey.hasRule("V3_SERVICE_TASK_SPI_KEY").shouldBeTrue() }
            val blankUrl = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"HTTP\" url=\"\"/>"))
            withClue("blank url = 缺席口径") { blankUrl.hasRule("V3_SERVICE_TASK_HTTP_URL").shouldBeTrue() }
            val blankMethod =
                compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" method=\"\"/>"), saveMode = true)
            blankMethod.success.shouldBeTrue()
            withClue("blank method 落缺省") {
                blankMethod.ir!!
                    .nodes
                    .first { it.key == "svc" }
                    .serviceTask!!
                    .method shouldBe "POST"
            }
        }

        test("serviceTask 直挂子元素三支——非 BPMN 容忍、事件定义记 SUBSET、其他 BPMN 落 else") {
            // 子元素噪声三元组：camunda 第三方 / BPMN 事件定义 / BPMN 其余元素
            val noise =
                "<camunda:properties id=\"cp\"/>" +
                    "<bpmn:messageEventDefinition id=\"med\"/>" +
                    "<bpmn:ioSpecification id=\"io\"/>"
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        serviceTask(
                            "svc",
                            ext = Kx.SERVICE_SPI_NOOP,
                            children = noise,
                        )
                        end("e")
                        flow("f1", "s", "svc")
                        flow("f2", "svc", "e")
                    }.build()
            val outcome = compileXml(xml)
            // 直挂事件定义 = recordUnknown（SUBSET_ELEMENT 拦发布）；camunda 第三方容忍；ioSpecification else 容忍
            outcome.hasRule("SUBSET_ELEMENT").shouldBeTrue()
            val unknowns =
                BpmnParser
                    .parse(xml)
                    .process
                    ?.unknownElements
                    .orEmpty()
                    .map { it.localName }
            unknowns shouldBe listOf("messageEventDefinition")
        }

        test("无 id 服务任务解析容错（orEmpty 缺省臂）") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        raw("<bpmn:serviceTask/>")
                        end("e")
                        flow("f1", "s", "e")
                    }.build()
            val parsed = BpmnParser.parse(xml)
            parsed.process!!
                .nodes
                .first { it.kind == NodeKind.SERVICE_TASK }
                .id shouldBe ""
        }

        test("MI 不随服务任务开放") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        serviceTask("svc", ext = Kx.SERVICE_SPI_NOOP, mi = true)
                        end("e")
                        flow("f1", "s", "svc")
                        flow("f2", "svc", "e")
                    }.build()
            val outcome = compileXml(xml)
            outcome.hasRule("SUBSET_MI_HOST").shouldBeTrue()
        }

        test("family 重复声明记 SUBSET_EXT_DUPLICATE（保留首个 + 发布档拦截）") {
            val outcome = compileXml(linearServiceTask(Kx.SERVICE_SPI_NOOP, Kx.SERVICE_SPI_NOOP))
            outcome.hasRule("SUBSET_EXT_DUPLICATE").shouldBeTrue()
            outcome.errorRules() shouldBe listOf("SUBSET_EXT_DUPLICATE")
            outcome.ir.shouldBeNull()
            val saved = compileXml(linearServiceTask(Kx.SERVICE_SPI_NOOP, Kx.SERVICE_SPI_NOOP), saveMode = true)
            withClue("保存档降 WARNING 保留首个声明落 IR") { saved.success.shouldBeTrue() }
        }

        test("userTask 宿主携 serviceTask family 免 SUBSET（family 白名单按元素族收录）") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = Kx.SERVICE_SPI_NOOP)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            val outcome = compileXml(xml)
            withClue("rules=${outcome.rules()}") { outcome.success.shouldBeTrue() }
            withClue("userTask 不消费 serviceTask 族") {
                outcome.ir!!
                    .nodes
                    .first { it.key == "t1" }
                    .serviceTask
                    .shouldBeNull()
            }
        }
    })
