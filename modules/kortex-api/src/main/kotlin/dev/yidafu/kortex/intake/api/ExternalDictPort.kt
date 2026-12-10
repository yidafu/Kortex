package dev.yidafu.kortex.intake.api

/*
 * 外部主数据字典读端口（2026-12-07 内网接入批；kortex-api 手写契约包 intake.api）。
 *
 * 落点与边界：契约在本包，实现只装 UWOC 接入面模块 `uwoc-intranet`（`intranet.base.BaseServiceDictAdapter`，
 * 2026-12-08 落点修订：公司接入代码不入装配根；经 OpenFeign + Nacos 服务发现打公司 base-service）。
 * 域模块与 `uwoc-*` 只依赖本端口——
 * 公司 `com.hzwaterit.common.entity.Result` / `DictVO` 止步于适配器，不得外溢进任何端口签名
 * （否则 `uwoc-*` 被迫依赖公司 jar，替换边界即破）。
 */

/** 字典条目（上游 `DictVO` 的语义投影；上游多余字段不进端口——按需在此扩列，不做无界透传） */
data class DictEntry(
    val code: String,
    val name: String,
)

/**
 * 外部主数据字典读端口（读面幂等、无副作用；调用方须自行决定缓存与降级，端口不藏缓存）。
 *
 * 失败语义（硬口径）：只有「确实取到」才正常返回。**上游不可达 / 超时 / 业务码非成功一律抛
 * [dev.yidafu.kortex.common.api.KortexException]` UPSTREAM_UNAVAILABLE`（50301 → HTTP 503）**，
 * 不返回空集合冒充成功——空集合的唯一含义是「该父码下确实没有条目」，与「取不到」必须可分辨。
 */
interface ExternalDictPort {
    /**
     * 按父码列条目。
     *
     * @param clientCode 公司侧客户端编码域（null = 交上游取默认域，与 base-service `clientCode` 可空语义一致）
     * @param parentCode 父码（字典族）
     */
    fun entries(
        clientCode: String?,
        parentCode: String,
    ): List<DictEntry>

    /**
     * 单码取名；上游对该码无条目时返回 null（区别于抛异常——「查无此码」是正常结论）。
     *
     * 上游同名端点回的是拼接串（一次可传多码）；端口只暴露单码形态，避免把「拼接顺序」这种
     * 上游实现细节写成本仓契约。
     */
    fun nameOf(
        clientCode: String?,
        parentCode: String,
        code: String,
    ): String?
}
