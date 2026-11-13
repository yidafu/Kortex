// 轻量 toast（保存/发布动作反馈位——UI 规范 §7 空态/加载行错误态同族：soft 底横幅 + 语义色）。
// 模块级事件 + Host 订阅形态：调用方零 props 接线（toast(msg) 即达），状态不入 React 树。
import * as stylex from "@stylexjs/stylex";
import { useEffect, useState } from "react";

export type ToastTone = "info" | "success" | "danger";

interface ToastItem {
  id: number;
  message: string;
  tone: ToastTone;
}

const styles = stylex.create({
  host: {
    bottom: 20,
    display: "flex",
    flexDirection: "column",
    gap: 8,
    position: "fixed",
    right: 20,
    zIndex: 200,
  },
  item: {
    alignItems: "center",
    borderStyle: "solid",
    borderWidth: 1,
    borderRadius: 6,
    boxShadow: "var(--kx-shadow-pop)",
    display: "flex",
    fontSize: 12.5,
    maxWidth: 420,
    padding: "8px 12px",
    whiteSpace: "pre-wrap",
  },
  info: {
    backgroundColor: "var(--kx-primary-soft)",
    borderColor: "color-mix(in srgb, var(--kx-primary) 30%, transparent)",
    color: "var(--kx-primary)",
  },
  success: {
    backgroundColor: "var(--kx-success-soft)",
    borderColor: "color-mix(in srgb, var(--kx-success) 30%, transparent)",
    color: "var(--kx-success)",
  },
  danger: {
    backgroundColor: "var(--kx-danger-soft)",
    borderColor: "color-mix(in srgb, var(--kx-danger) 30%, transparent)",
    color: "var(--kx-danger)",
  },
});

let seq = 0;
type Listener = (items: ToastItem[]) => void;
const listeners = new Set<Listener>();
let items: ToastItem[] = [];

function emit() {
  for (const listener of listeners) listener(items);
}

/** 弹出提示（默认 3.5s 自动消失；Host 未挂载时静默丢弃——低频管理面可接受） */
export function toast(message: string, tone: ToastTone = "info"): void {
  if (typeof window === "undefined") return;
  const id = ++seq;
  items = [...items, { id, message, tone }];
  emit();
  window.setTimeout(() => {
    items = items.filter((item) => item.id !== id);
    emit();
  }, 3500);
}

/** 渲染位：挂一次于 AppShell（apps/web 根装配）；测试内可独立挂载 */
export function ToastHost() {
  const [current, setCurrent] = useState<ToastItem[]>(() => items);
  useEffect(() => {
    const listener: Listener = (next) => setCurrent(next);
    listeners.add(listener);
    return () => {
      listeners.delete(listener);
    };
  }, []);
  if (current.length === 0) return null;
  return (
    <div aria-live="polite" {...stylex.props(styles.host)}>
      {current.map((item) => (
        <div key={item.id} role="status" {...stylex.props(styles.item, styles[item.tone])}>
          {item.message}
        </div>
      ))}
    </div>
  );
}

/** 测试隔离口：清空在途提示（仅测试消费） */
export function clearToasts(): void {
  items = [];
  emit();
}
