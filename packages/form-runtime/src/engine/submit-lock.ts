/**
 * 提交防重锁（FE-PKG-01；原仓 @kortex/ui submit-lock 的包内承载）。
 *
 * api-client 幂等键每请求各带新 UUIDv7，服务端对双击会落两条不可分辨的记录——前端
 * 在途锁是唯一防线。内置提交按钮与外部 ref.submit() 命令通道共用同一把锁（双击
 * 竞态防线逐字保留）；异常路径 finally 释放，锁不泄漏。
 */

import { useCallback, useRef, useState } from "react";

export interface SubmitLock {
  /** 在途 true = 提交按钮禁用 + 后续触发吞没 */
  locking: boolean;
  /** 包裹提交动作：在途即吞没；执行完（含异常）释放 */
  run: (action: () => Promise<void>) => Promise<void>;
}

export function useSubmitLock(): SubmitLock {
  const [locking, setLocking] = useState(false);
  const inFlightRef = useRef(false);

  const run = useCallback(async (action: () => Promise<void>): Promise<void> => {
    if (inFlightRef.current) return;
    inFlightRef.current = true;
    setLocking(true);
    try {
      await action();
    } finally {
      inFlightRef.current = false;
      setLocking(false);
    }
  }, []);

  return { locking, run };
}
