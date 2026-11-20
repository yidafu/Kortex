// 操作人身份载体（auth 面落码前最小载体——X-Actor-Id 头随请求发送；登录态接入后收编）。
// 自 runtime-client.ts 上收 app 级 lib：身份是全局面（AppShell 头像设置位消费），不属 workbench 单域。
// 落库位 localStorage（隐私模式等存储不可用场景静默降级缺省值）。
export const ACTOR_STORAGE_KEY = "kortex.dev-actor-id";
export const DEFAULT_DEV_ACTOR = "dev-user";

/** 当前操作人身份（每次读实时取存储——设置弹框保存后既有客户端包装无需失效） */
export function currentActorId(): string {
  try {
    return globalThis.localStorage?.getItem(ACTOR_STORAGE_KEY) ?? DEFAULT_DEV_ACTOR;
  } catch {
    return DEFAULT_DEV_ACTOR;
  }
}

/**
 * 身份写入（AppShell 头像设置弹框 / 测试钉固定 actor）。
 * 空串（含全空白）= 清除落库值恢复缺省 dev-user。
 */
export function setDevActorId(actorId: string): void {
  try {
    const trimmed = actorId.trim();
    if (trimmed === "") {
      globalThis.localStorage?.removeItem(ACTOR_STORAGE_KEY);
      return;
    }
    globalThis.localStorage?.setItem(ACTOR_STORAGE_KEY, trimmed);
  } catch {
    // 存储不可用（隐私模式等）——身份落缺省
  }
}
