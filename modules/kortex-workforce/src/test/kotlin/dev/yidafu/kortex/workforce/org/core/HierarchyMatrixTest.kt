package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.workforce.org.domain.table.OrgType
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe

/*
 * HierarchyMatrix 纯函数单测（W1 单测位：默认矩阵五类型 × 合法/非法父逐对 + parse 覆写形态）。
 */
class HierarchyMatrixTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("默认矩阵 roots 仅 GROUP 与 COMPANY 可作根") {
            val m = HierarchyMatrix.parse(HierarchyMatrix.DEFAULT)
            m.isAllowed(OrgType.GROUP, null).shouldBeTrue()
            m.isAllowed(OrgType.COMPANY, null).shouldBeTrue()
            m.isAllowed(OrgType.DEPT, null).shouldBeFalse()
            m.isAllowed(OrgType.CREW, null).shouldBeFalse()
            m.isAllowed(OrgType.POSITION, null).shouldBeFalse()
        }

        test("默认矩阵五类型合法父逐对") {
            val m = HierarchyMatrix.parse(HierarchyMatrix.DEFAULT)
            // GROUP 只可挂 GROUP
            m.isAllowed(OrgType.GROUP, OrgType.GROUP).shouldBeTrue()
            m.isAllowed(OrgType.GROUP, OrgType.COMPANY).shouldBeFalse()
            // COMPANY 可挂 GROUP/COMPANY
            m.isAllowed(OrgType.COMPANY, OrgType.GROUP).shouldBeTrue()
            m.isAllowed(OrgType.COMPANY, OrgType.COMPANY).shouldBeTrue()
            m.isAllowed(OrgType.COMPANY, OrgType.DEPT).shouldBeFalse()
            // DEPT 可挂 COMPANY/DEPT
            m.isAllowed(OrgType.DEPT, OrgType.COMPANY).shouldBeTrue()
            m.isAllowed(OrgType.DEPT, OrgType.DEPT).shouldBeTrue()
            m.isAllowed(OrgType.DEPT, OrgType.CREW).shouldBeFalse()
            // CREW 可挂 COMPANY/DEPT
            m.isAllowed(OrgType.CREW, OrgType.COMPANY).shouldBeTrue()
            m.isAllowed(OrgType.CREW, OrgType.DEPT).shouldBeTrue()
            m.isAllowed(OrgType.CREW, OrgType.GROUP).shouldBeFalse()
            m.isAllowed(OrgType.CREW, OrgType.CREW).shouldBeFalse()
            // POSITION 可挂 DEPT/CREW
            m.isAllowed(OrgType.POSITION, OrgType.DEPT).shouldBeTrue()
            m.isAllowed(OrgType.POSITION, OrgType.CREW).shouldBeTrue()
            m.isAllowed(OrgType.POSITION, OrgType.COMPANY).shouldBeFalse()
        }

        test("parse 覆写形态生效") {
            val m = HierarchyMatrix.parse("roots=COMPANY;COMPANY=COMPANY;DEPT=COMPANY")
            m.isAllowed(OrgType.COMPANY, null).shouldBeTrue()
            m.isAllowed(OrgType.GROUP, null).shouldBeFalse()
            m.isAllowed(OrgType.COMPANY, OrgType.COMPANY).shouldBeTrue()
            m.isAllowed(OrgType.DEPT, OrgType.COMPANY).shouldBeTrue()
            // 覆写后未声明的父子对不放行（覆写整体替换语义）
            m.isAllowed(OrgType.DEPT, OrgType.DEPT).shouldBeFalse()
        }

        test("parse 空白段与空 roots 值容忍") {
            val m = HierarchyMatrix.parse("roots=GROUP,COMPANY;;GROUP=GROUP")
            m.isAllowed(OrgType.COMPANY, null).shouldBeTrue()
            m.isAllowed(OrgType.GROUP, OrgType.GROUP).shouldBeTrue()
        }

        test("parse 非法枚举段 fail-fast") {
            val badRoot = shouldThrow<IllegalArgumentException> { HierarchyMatrix.parse("roots=NOT_A_TYPE") }
            withClue("实际：${badRoot.message}") {
                badRoot.message
                    .orEmpty()
                    .contains("NOT_A_TYPE")
                    .shouldBeTrue()
            }
            val badParent = shouldThrow<IllegalArgumentException> { HierarchyMatrix.parse("DEPT=COMPANY,BOGUS") }
            withClue("实际：${badParent.message}") {
                badParent.message
                    .orEmpty()
                    .contains("BOGUS")
                    .shouldBeTrue()
            }
        }

        test("parse 无等号段与空值分量容忍") {
            // 无 '=' 段：key 非空但无值 → 声明空父集（不放行任何父）
            val bare = HierarchyMatrix.parse("GROUP;roots=GROUP")
            bare.isAllowed(OrgType.GROUP, null).shouldBeTrue()
            bare.isAllowed(OrgType.GROUP, OrgType.GROUP).shouldBeFalse()
            // 尾逗号空分量被滤除
            val trailing = HierarchyMatrix.parse("roots=GROUP,;DEPT=COMPANY,")
            trailing.isAllowed(OrgType.GROUP, null).shouldBeTrue()
            trailing.isAllowed(OrgType.DEPT, OrgType.COMPANY).shouldBeTrue()
            trailing.isAllowed(OrgType.DEPT, OrgType.DEPT).shouldBeFalse()
        }

        test("isAllowed 未声明子类型父集为空集不放行") {
            val m = HierarchyMatrix.parse("roots=GROUP;GROUP=GROUP")
            // CREW 无声明段 → allowedParents[CREW] = null → 安全调用链回落 false
            m.isAllowed(OrgType.CREW, OrgType.DEPT).shouldBeFalse()
            // getter 覆盖：allowedParents 投影与构造一致
            m.allowedParents[OrgType.GROUP] shouldBe setOf(OrgType.GROUP)
            (m.allowedParents.keys - setOf(OrgType.GROUP)) shouldBe emptySet<OrgType>()
        }

        test("WorkforceProperties 覆写键接入——空值回落默认矩阵") {
            WorkforceProperties("", 0.5).hierarchyMatrix().isAllowed(OrgType.GROUP, null).shouldBeTrue()
            val overridden = WorkforceProperties("roots=DEPT", 0.5).hierarchyMatrix()
            overridden.isAllowed(OrgType.DEPT, null).shouldBeTrue()
            overridden.isAllowed(OrgType.GROUP, null).shouldBeFalse()
            overridden.rootTypes shouldBe
                setOf(OrgType.DEPT)
        }
    })
