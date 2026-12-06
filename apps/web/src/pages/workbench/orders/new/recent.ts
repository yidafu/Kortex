// 最近发起 chips（§2-11-⑫——原仓 recent.ts 同名形态承接；localStorage 定长去重前列）。
// 写入时机 = 提交成功跳转前（失败 / 暂存不写）；去重按 typeCode 置顶。
export interface RecentLaunch {
  typeCode: string;
  name: string;
  formKey: string;
}

const RECENT_STORAGE_KEY = "kortex.workbench.launch.recent";
const RECENT_LIMIT = 8;

export function readRecents(): RecentLaunch[] {
  try {
    const raw = globalThis.localStorage?.getItem(RECENT_STORAGE_KEY);
    if (raw === undefined || raw === null || raw === "") return [];
    const parsed: unknown = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed
      .filter(
        (item): item is RecentLaunch =>
          typeof item?.typeCode === "string" &&
          typeof item?.formKey === "string" &&
          typeof item?.name === "string",
      )
      .slice(0, RECENT_LIMIT);
  } catch {
    return [];
  }
}

/** 置顶写入（提交成功时调用）；返回写入后的前列（调用方可直接渲染） */
export function writeRecent(entry: RecentLaunch): RecentLaunch[] {
  const next = [entry, ...readRecents().filter((item) => item.typeCode !== entry.typeCode)].slice(
    0,
    RECENT_LIMIT,
  );
  try {
    globalThis.localStorage?.setItem(RECENT_STORAGE_KEY, JSON.stringify(next));
  } catch {
    // 存储不可用（隐私模式等）——内存内前列仍返回，不阻塞发起链
  }
  return next;
}
