package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutActionIr
import dev.yidafu.kortex.flow.core.definition.ir.TransferredHandlerVisibilityIr
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 值域解析单源全分支（校验与 IR 映射共用——本类分支即两消费面分支） */
class AttrParsersTest {
    @Test
    fun `approval policy 值域`() {
        assertEquals(ApprovalPolicyIr.ALL, AttrParsers.parseApprovalPolicy("ALL"))
        assertEquals(ApprovalPolicyIr.ANY, AttrParsers.parseApprovalPolicy("ANY"))
        assertEquals(ApprovalPolicyIr.M_OF_N, AttrParsers.parseApprovalPolicy("M_OF_N"))
        assertNull(AttrParsers.parseApprovalPolicy("MAJORITY"))
        assertNull(AttrParsers.parseApprovalPolicy(null))
    }

    @Test
    fun `rejectMode 值域`() {
        assertEquals(RejectModeIr.JUMP, AttrParsers.parseRejectMode("JUMP"))
        assertEquals(RejectModeIr.TERMINATE, AttrParsers.parseRejectMode("TERMINATE"))
        assertNull(AttrParsers.parseRejectMode("BACK"))
        assertNull(AttrParsers.parseRejectMode(null))
    }

    @Test
    fun `timeoutActions 全段合法才采纳`() {
        assertEquals(
            listOf(TimeoutActionIr.REMIND, TimeoutActionIr.URGE),
            AttrParsers.parseTimeoutActions("REMIND, URGE"),
        )
        assertEquals(listOf(TimeoutActionIr.AUTO_REJECT), AttrParsers.parseTimeoutActions("AUTO_REJECT"))
        assertNull(AttrParsers.parseTimeoutActions("REMIND,NOPE"))
        assertNull(AttrParsers.parseTimeoutActions(""))
        assertNull(AttrParsers.parseTimeoutActions(null))
    }

    @Test
    fun `versionPolicy 与 visibility 值域`() {
        assertEquals(VersionPolicyIr.FIXED, AttrParsers.parseVersionPolicy("FIXED"))
        assertEquals(VersionPolicyIr.FOLLOW_LATEST, AttrParsers.parseVersionPolicy("FOLLOW_LATEST"))
        assertNull(AttrParsers.parseVersionPolicy("PIN"))
        assertNull(AttrParsers.parseVersionPolicy(null))
        assertEquals(TransferredHandlerVisibilityIr.ALL, AttrParsers.parseVisibility("ALL"))
        assertEquals(TransferredHandlerVisibilityIr.CURRENT, AttrParsers.parseVisibility("CURRENT"))
        assertNull(AttrParsers.parseVisibility("REMOVED"))
        assertNull(AttrParsers.parseVisibility(null))
    }

    @Test
    fun `整数与严格布尔`() {
        assertEquals(3, AttrParsers.parseInt("3"))
        assertNull(AttrParsers.parseInt("x"))
        assertEquals(true, AttrParsers.parseBoolStrict("true"))
        assertEquals(false, AttrParsers.parseBoolStrict("false"))
        assertNull(AttrParsers.parseBoolStrict("yes"))
    }

    @Test
    fun `逗号线拆分 trim 去空段`() {
        assertEquals(listOf("a", "b", "c"), AttrParsers.splitCsv("a, b ,,c"))
        assertEquals(emptyList(), AttrParsers.splitCsv(null))
        assertEquals(emptyList(), AttrParsers.splitCsv("  "))
        assertEquals(listOf("solo"), AttrParsers.splitCsv("solo"))
    }

    @Test
    fun `空段探测`() {
        assertTrue(AttrParsers.hasBlankSegment("a,,b"))
        assertTrue(AttrParsers.hasBlankSegment("a, ,b"))
        assertFalse(AttrParsers.hasBlankSegment("a,b"))
        assertFalse(AttrParsers.hasBlankSegment(null))
    }
}
