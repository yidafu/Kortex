package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutActionIr
import dev.yidafu.kortex.flow.core.definition.ir.TransferredHandlerVisibilityIr
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/** 值域解析单源全分支（校验与 IR 映射共用——本类分支即两消费面分支） */
class AttrParsersTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("approval policy 值域") {
            AttrParsers.parseApprovalPolicy("ALL") shouldBe ApprovalPolicyIr.ALL
            AttrParsers.parseApprovalPolicy("ANY") shouldBe ApprovalPolicyIr.ANY
            AttrParsers.parseApprovalPolicy("M_OF_N") shouldBe ApprovalPolicyIr.M_OF_N
            AttrParsers.parseApprovalPolicy("MAJORITY").shouldBeNull()
            AttrParsers.parseApprovalPolicy(null).shouldBeNull()
        }

        test("rejectMode 值域") {
            AttrParsers.parseRejectMode("JUMP") shouldBe RejectModeIr.JUMP
            AttrParsers.parseRejectMode("TERMINATE") shouldBe RejectModeIr.TERMINATE
            AttrParsers.parseRejectMode("BACK").shouldBeNull()
            AttrParsers.parseRejectMode(null).shouldBeNull()
        }

        test("timeoutActions 全段合法才采纳") {
            AttrParsers.parseTimeoutActions("REMIND, URGE") shouldBe
                listOf(
                    TimeoutActionIr.REMIND,
                    TimeoutActionIr.URGE,
                )
            AttrParsers.parseTimeoutActions("AUTO_REJECT") shouldBe listOf(TimeoutActionIr.AUTO_REJECT)
            AttrParsers.parseTimeoutActions("REMIND,NOPE").shouldBeNull()
            AttrParsers.parseTimeoutActions("").shouldBeNull()
            AttrParsers.parseTimeoutActions(null).shouldBeNull()
        }

        test("versionPolicy 与 visibility 值域") {
            AttrParsers.parseVersionPolicy("FIXED") shouldBe VersionPolicyIr.FIXED
            AttrParsers.parseVersionPolicy("FOLLOW_LATEST") shouldBe VersionPolicyIr.FOLLOW_LATEST
            AttrParsers.parseVersionPolicy("PIN").shouldBeNull()
            AttrParsers.parseVersionPolicy(null).shouldBeNull()
            AttrParsers.parseVisibility("ALL") shouldBe TransferredHandlerVisibilityIr.ALL
            AttrParsers.parseVisibility("CURRENT") shouldBe TransferredHandlerVisibilityIr.CURRENT
            AttrParsers.parseVisibility("REMOVED").shouldBeNull()
            AttrParsers.parseVisibility(null).shouldBeNull()
        }

        test("整数与严格布尔") {
            AttrParsers.parseInt("3") shouldBe 3
            AttrParsers.parseInt("x").shouldBeNull()
            AttrParsers.parseBoolStrict("true") shouldBe true
            AttrParsers.parseBoolStrict("false") shouldBe false
            AttrParsers.parseBoolStrict("yes").shouldBeNull()
        }

        test("逗号线拆分 trim 去空段") {
            AttrParsers.splitCsv("a, b ,,c") shouldBe listOf("a", "b", "c")
            AttrParsers.splitCsv(null) shouldBe emptyList()
            AttrParsers.splitCsv("  ") shouldBe emptyList()
            AttrParsers.splitCsv("solo") shouldBe listOf("solo")
        }

        test("空段探测") {
            AttrParsers.hasBlankSegment("a,,b") shouldBe true
            AttrParsers.hasBlankSegment("a, ,b") shouldBe true
            AttrParsers.hasBlankSegment("a,b") shouldBe false
            AttrParsers.hasBlankSegment(null) shouldBe false
        }
    })
