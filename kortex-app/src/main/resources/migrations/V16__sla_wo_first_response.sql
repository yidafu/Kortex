-- V16: SLA 工单首响钟（R11-e，表单域 §4.11.5 + SLA域核心设计 §2.4.1 形态提案）
-- kx_wo_deadline 增 expected_response_at：首响钟武装位兼预期响应时刻投影列（arm 落值 /
-- disarm 清位 / INVALID 复活清位；TTO 目标由 SLA 域按绑定策略自算——执行器不计算策略）。
-- ⑤ 段首响越限扫描随 P6.6（谓词 = expected_response_at IS NOT NULL，本列即武装标记）。
ALTER TABLE kx_wo_deadline ADD COLUMN expected_response_at TIMESTAMPTZ;
