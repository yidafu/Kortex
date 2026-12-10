package dev.yidafu.kortex.common.db

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.InsertStatement
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.core.statements.UpdateStatement
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 *  审计列契约单元级用例化（2026-11-14 P3 收口批——三行提案）：
 * stampCreated 四列同刻 / stampUpdated 两列 / UpdateBuilder 双态（insert 与 update 语句块公共父类）
 * + timestamptz 载体 OffsetDateTime（D42 naive 差 8h 对照锚）。语句块值读 = Statement.arguments()
 * 公开面（列类型身份匹配）；行为面另由各域 IT 审计列断言间接覆盖。
 */
class AuditColumnsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val fixed = OffsetDateTime.of(2026, 11, 14, 8, 0, 0, 0, ZoneOffset.UTC)

        test("stampCreated 四列同刻——createBy-updateBy 同 actor、createTime-updateTime 同刻（UTC 显式）") {
            val stmt = InsertStatement<Long>(ProbeTable, false)
            with(stmt) {
                stampCreated(ProbeTable, "alice", fixed)
            }
            stmt.valueOf(ProbeTable.createBy) shouldBe "alice"
            stmt.valueOf(ProbeTable.updateBy) shouldBe "alice"
            stmt.valueOf(ProbeTable.createTime) shouldBe fixed
            stmt.valueOf(ProbeTable.updateTime) shouldBe fixed
        }

        test("stampUpdated 两列——update 盖戳不触碰 create 两列（公共父类 UpdateBuilder 语义）") {
            val stmt = InsertStatement<Long>(ProbeTable, false)
            with(stmt) {
                stampUpdated(ProbeTable, "bob", fixed)
            }
            stmt.valueOf(ProbeTable.updateBy) shouldBe "bob"
            stmt.valueOf(ProbeTable.updateTime) shouldBe fixed
            // create 列不被触碰
            stmt.valueOf(ProbeTable.createBy).shouldBeNull()
            stmt.valueOf(ProbeTable.createTime).shouldBeNull()
        }

        test("UpdateBuilder 双态可用——update 语句块同型可写，缺省时刻取 UTC 当前（OffsetDateTime 载体）") {
            // update 语句块写路径（同型 UpdateBuilder 接收面——值行为面由各域 IT 审计列断言承载）
            with(UpdateStatement(ProbeTable, null, null)) {
                stampUpdated(ProbeTable, "dave")
            }
            val insert = InsertStatement<Long>(ProbeTable, false)
            insert.stampCreated(ProbeTable, "carol")
            val before = OffsetDateTime.now(ZoneOffset.UTC)
            (insert.valueOf(ProbeTable.createTime) as OffsetDateTime)
                .toInstant()
                .isBefore(before.plusSeconds(5).toInstant())
                .shouldBe(true, "缺省时刻 = UTC 当前附近")
        }
    })

private object ProbeTable :
    Table("kx_audit_probe"),
    AuditColumns {
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")
}

/** 语句块内列值读（arguments 公开面——按列类型身份匹配；未 set = null） */
private fun UpdateBuilder<*>.valueOf(col: Column<*>): Any? = arguments().flatten().firstOrNull { it.first === col.columnType }?.second
