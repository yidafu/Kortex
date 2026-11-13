-- V11 消息域 N1：kx_outbox_event 匹配状态机列增补（消息通知域核心设计 §2.3.1——V3 切片 A 最小面
-- 的 N1 扩展，零新表；列集人工对照 = modules/kortex-message outbox/domain/table/OutboxEventTable.kt）。
-- 匹配三态机（status 值域 PENDING_MATCH/MATCHED/FAILED + 切片 A 旧值 PENDING 拾取兼容——
-- common OutboxJdbcPublisher 仍写 PENDING，物理收编由主会话集线批执行）/
-- FAILED 补偿退避族（match_retry_count 上限 8 + next_match_at 60s×2^n 封顶 30min，§2.5.5）/
-- task_id = KEvent.scope 三键之一（§2.4.2；站内信 target_type 推导取值源随任务面批启用）。
-- 与 §2.3.1 目标面的剩余差异（本批不动，差异注记见 Table 对象 KDoc）：
-- actor_snapshot 仍 varchar(128)（username 快照——jsonb ActorSnapshotCarrier 化随列宽需求）/
-- payload 仍 NOT NULL（KEvent.payload 可空 → 入箱空对象落库）/ doc_version 切片 A 遗留列保留（新载体不写）/
-- status 列 DEFAULT 仍 'PENDING'（入箱显式写值，缺省位不动）。
ALTER TABLE kx_outbox_event
    ADD COLUMN match_result      TEXT,
    ADD COLUMN match_error       VARCHAR(512),
    ADD COLUMN match_retry_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN next_match_at     TIMESTAMPTZ,
    ADD COLUMN task_id           VARCHAR(64);

-- 匹配拾取谓词专用索引（status + 到期时刻；§2.3.1 idx_outbox_event_status_next——
-- peekDueIds/claimForMatch/resetExpiredFailed 三查询共谓词）
CREATE INDEX idx_outbox_event_status_next ON kx_outbox_event (status, next_match_at);
