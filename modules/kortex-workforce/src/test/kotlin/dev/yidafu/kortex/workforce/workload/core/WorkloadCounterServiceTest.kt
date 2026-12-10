package dev.yidafu.kortex.workforce.workload.core

import dev.yidafu.kortex.workforce.api.PersonDelta
import dev.yidafu.kortex.workforce.org.core.WorkforceProperties
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.table.PersonRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadRepository
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus

/*
 * 负载计数尽力而为档臂矩阵纯 JVM 直测：空增量跳过 / 反查失败 warn 不抛 / 查无此人静默 /
 * 单人写入失败不阻断后续人 / 正常路径逐人直达 / 默认端口执行面异常兜住。
 * 端口经构造器注入（PersonLookupPort / WorkloadAdjustPort），不再事后改写生产对象的 internal var。
 * REQUIRES_NEW 事务真身由 IT 覆盖；此处仅验证编排臂与各失败语义。
 */

/** 行为域：负载计数尽力而为档臂矩阵（端口经构造器注入）。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class WorkloadCounterServiceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun service(
            lookup: PersonLookupPort = PersonLookupPort { emptyList() },
            adjust: WorkloadAdjustPort = WorkloadAdjustPort { _, _ -> },
        ): WorkloadCounterService =
            WorkloadCounterService(
                WorkloadRepository(),
                PersonRepository(),
                WorkforceProperties("", 0.5),
                StubTxManager(),
                lookup,
                adjust,
            )

        fun delta(
            username: String = "alice",
            signed: Int = 1,
        ) = PersonDelta(username, signed, 0, 0, 0)

        fun person(
            id: Long,
            username: String,
        ) = PersonRow(
            id = id,
            username = username,
            employeeNo = null,
            name = "甲",
            status = PersonStatus.ACTIVE,
            superiorId = null,
            homeRegionKey = null,
            serviceRegionKeys = null,
            mobile = null,
            email = null,
            extJson = null,
            versionNo = 0,
        )

        test("空增量全零——跳过（反查零触发）") {
            var lookedUp = false
            val svc =
                service(
                    lookup =
                        PersonLookupPort {
                            lookedUp = true
                            emptyList()
                        },
                )
            svc.applyDeltas(listOf(PersonDelta("alice", 0, 0, 0, 0)))
            lookedUp.shouldBeFalse()
        }

        test("反查失败——warn 不抛且写入零触发（尽力而为档）") {
            var adjusted = 0
            val svc =
                service(
                    lookup = PersonLookupPort { error("db down") },
                    adjust = WorkloadAdjustPort { _, _ -> adjusted++ },
                )
            runCatching { svc.applyDeltas(listOf(delta())) }.isSuccess.shouldBeTrue()
            adjusted shouldBe 0
        }

        test("查无此人——静默跳过（username 键纪律 D23）") {
            var adjusted = 0
            val svc =
                service(
                    lookup = PersonLookupPort { emptyList() },
                    adjust = WorkloadAdjustPort { _, _ -> adjusted++ },
                )
            svc.applyDeltas(listOf(delta("ghost")))
            adjusted shouldBe 0
        }

        test("写入失败——warn 不抛且后续人员仍被处理（每日校准自愈面）") {
            val adjustedIds = mutableListOf<Long>()
            val svc =
                service(
                    lookup = PersonLookupPort { listOf(person(7, "alice"), person(9, "bob")) },
                    adjust =
                        WorkloadAdjustPort { personId, _ ->
                            if (personId == 7L) error("write conflict") else adjustedIds.add(personId)
                        },
                )
            runCatching { svc.applyDeltas(listOf(delta("alice"), delta("bob"))) }.isSuccess.shouldBeTrue()
            withClue("单人写入失败不得阻断后续人员") { adjustedIds shouldBe listOf(9L) }
        }

        test("正常路径——personId 直达且多人逐人") {
            val adjustedIds = mutableListOf<Long>()
            val svc =
                service(
                    lookup = PersonLookupPort { listOf(person(7, "alice"), person(9, "bob")) },
                    adjust = WorkloadAdjustPort { personId, _ -> adjustedIds.add(personId) },
                )
            svc.applyDeltas(listOf(delta("alice"), delta("bob", signed = 2), delta("ghost")))
            adjustedIds shouldBe listOf(7L, 9L)
        }

        test("默认端口执行面——仓储不可用被尽力而为档兜住") {
            // 不传端口 = 走生产默认实现（readTx + personRepo / REQUIRES_NEW + workloadRepo）。
            // 纯 JVM 无 DataSource，仓储调用必抛；编排层必须吞掉且不影响调用方。
            // 阳性对照：可观测 TxManager 证明事务真的开启、仓储异常真的触发回滚——否则
            // 「不抛」也可能来自代码提前 return / 空跑，旧断言只验 isSuccess 无法区分。
            val lookupTx = StubTxManager()
            val lookupSide =
                WorkloadCounterService(
                    WorkloadRepository(),
                    PersonRepository(),
                    WorkforceProperties("", 0.5),
                    lookupTx,
                )
            runCatching { lookupSide.applyDeltas(listOf(delta())) }.isSuccess.shouldBeTrue()
            withClue("默认反查端口必须真实进入 readTx") { lookupTx.transactions shouldBe 1 }
            withClue("反查仓储异常必须触发回滚（故障注入生效）") { lookupTx.rollbacks shouldBe 1 }
            withClue("失败路径不得提交") { lookupTx.commits shouldBe 0 }

            val adjustTx = StubTxManager()
            val adjustSide =
                WorkloadCounterService(
                    WorkloadRepository(),
                    PersonRepository(),
                    WorkforceProperties("", 0.5),
                    adjustTx,
                    personLookupPort = PersonLookupPort { listOf(person(7, "alice")) },
                )
            runCatching { adjustSide.applyDeltas(listOf(delta())) }.isSuccess.shouldBeTrue()
            withClue("默认写入端口必须真实进入 REQUIRES_NEW 短事务") { adjustTx.transactions shouldBe 1 }
            withClue("写入仓储异常必须触发回滚（故障注入生效）") { adjustTx.rollbacks shouldBe 1 }
            withClue("失败路径不得提交") { adjustTx.commits shouldBe 0 }
        }

        test("PersonDelta isEmpty 语义——单件零增量亦跳过") {
            val d = PersonDelta("x", 0, 0, 0, 0)
            d.isEmpty.shouldBeTrue()
            delta().isEmpty.shouldBeFalse()
        }
    })

// ---------- 替身下移到文件级私有（原类级 private 嵌套类——spec 构造 lambda 内不得声明 private 类型） ----------

private class StubTxManager : PlatformTransactionManager {
    var transactions = 0
        private set
    var commits = 0
        private set
    var rollbacks = 0
        private set

    override fun getTransaction(definition: TransactionDefinition?): TransactionStatus {
        transactions++
        return SimpleTransactionStatus()
    }

    override fun commit(status: TransactionStatus) {
        commits++
    }

    override fun rollback(status: TransactionStatus) {
        rollbacks++
    }
}
