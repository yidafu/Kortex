package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadPort
import dev.yidafu.kortex.design.modeling.form.core.port.WoTypeQueryPort
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/*
 * 裸服务单测（仓 = 无依赖 @Component 可直构；仅打先于仓调用的校验段——事务面归 IT）：
 * 覆盖 list 状态解析臂与 create 键长臂的残余探针。
 */

class FormDefServiceUnitTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val noTables =
            object : TableRegistryReadPort {
                override fun entriesOf(tableNames: Collection<String>): List<TableRegistryRow> = emptyList()

                override fun countActiveTables(): Int = 0
            }
        val noWotype =
            object : WoTypeQueryPort {
                override fun get(typeCode: String): WoTypeRow? = null

                override fun isLaunchable(typeCode: String): Boolean = false

                override fun ancestryEnabled(typeCode: String): Boolean = false
            }
        val service =
            FormDefService(FormDefRepository(), FormFieldRepository(), FieldBindingRepository(), noTables, noWotype, NoOpAuditRecorder)

        afterTest {
            ActorContext.clear()
        }

        test("状态过滤非法值 42201") {
            val ex = shouldThrow<KortexException> { service.list(1, 20, null, "NOT_A_STATUS") }
            ex.errorCode.code shouldBe 42201
        }

        test("键长过短与过长") {
            ActorContext.set(ActorSnapshot(username = "unit"))
            val short = shouldThrow<KortexException> { service.create(FormDefService.CreateCmd("a", "过短", null, null, null)) }
            short.errorCode.code shouldBe 42201
            val long = shouldThrow<KortexException> { service.create(FormDefService.CreateCmd("a".repeat(65), "过长", null, null, null)) }
            long.errorCode.code shouldBe 42201
        }
    })
