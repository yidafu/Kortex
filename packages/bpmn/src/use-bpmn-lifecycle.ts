import { useEffect, useRef, useState, type RefObject } from "react";
import { zoomFitCanvas } from "./viewer";

/** bpmn-js 实例最小结构面（diagram-js Diagram API：挂载/销毁/服务取用） */
export interface BpmnInstanceLike {
  attachTo(container: HTMLElement): void;
  destroy(): void;
  get<T>(name: string, strict: boolean): T;
}

/** 生命周期装配差异面：modeler/viewer 同构段的参数化点 */
export interface BpmnLifecycleHandlers<T> {
  /** 实例工厂（createKortexModeler / createKortexViewer） */
  create: () => T;
  /** 实例导入通道（importXml / viewerImportXml） */
  importXml: (instance: T, xml: string) => Promise<{ warnings: string[] }>;
  /** prop xml → 实际待导入串；返回 null = 本轮跳过且不记重导游标（viewer undefined = 等待外部载入） */
  resolveXml: (xml: string | undefined) => string | null;
  /** 重导去重键（同键重渲染不重导；modeler 归一 undefined→""，viewer 原样） */
  dedupeKey: (xml: string | undefined) => string | undefined;
  /** 导入成功后附加副作用（viewer 高亮重放靠 importSeq 推进驱动） */
  afterImported?: () => void;
  /** 卸载清理附加动作（viewer 清已打 marker 游标） */
  onTeardown?: () => void;
}

/**
 * bpmn-js 实例 React 生命周期收口（BpmnModeler/BpmnViewer 三段同构上收，原仓趟通口径移植）：
 * 销毁守卫语义——
 * StrictMode 双挂载守卫：首挂装载 effect 清理时首轮 importXML 仍在途，
 * 在途即 destroy() 会打断导入（导入结果与容器错位，画布空白且无报错）。因此：
 * ① 卸载清理延迟到在途导入 settle 后再销毁（所有权守卫防误杀后继实例）；
 * ② 同实例导入串行化（xml 快速切换时前一轮 settle 后再导入，杜绝并发导入交叉写画布）；
 * ③ attach 前清容器（延迟销毁窗口内残留画布 DOM 不与后继实例叠画）；
 * ④ 导入失败经 importError 呈覆盖层（宿主组件渲染），同步经 onImportError 上抛。
 */
export function useBpmnLifecycle<T extends BpmnInstanceLike>(
  xml: string | undefined,
  handlers: BpmnLifecycleHandlers<T>,
  callbacks: {
    onCreated?: (instance: T) => void;
    onImported?: (warnings: string[]) => void;
    onImportError?: (error: Error) => void;
  },
): {
  containerRef: RefObject<HTMLDivElement | null>;
  instanceRef: RefObject<T | null>;
  importError: string | null;
} {
  const containerRef = useRef<HTMLDivElement | null>(null);
  const instanceRef = useRef<T | null>(null);
  const lastXmlRef = useRef<string | undefined>(undefined);
  const handlersRef = useRef(handlers);
  const callbacksRef = useRef(callbacks);
  // 当前实例在途导入 promise（串行化锚 + 延迟销毁判定；settle 恒 resolve 不 reject）
  const inflightRef = useRef<Promise<unknown> | null>(null);
  const [importError, setImportError] = useState<string | null>(null);

  useEffect(() => {
    handlersRef.current = handlers;
    callbacksRef.current = callbacks;
  });

  useEffect(() => {
    const container = containerRef.current;
    const instance = handlersRef.current.create();
    instanceRef.current = instance;
    // 卸载旗标持有器（effect 局部对象——React Compiler immutability 规则禁渲染闭包内
    // 变量重赋值，对象属性写等效且不触发规则；语义与原仓 disposed 逐字等同）
    const lifecycle = { disposed: false };
    if (container) {
      // attach 前清容器：StrictMode 首挂清理延迟销毁时，前一实例残留画布 DOM 会与后继实例叠画
      container.replaceChildren();
      instance.attachTo(container);
    }
    callbacksRef.current.onCreated?.(instance);
    return () => {
      lifecycle.disposed = true;
      // 重导判定游标同步复位（与延迟销毁解耦——后继实例须重导）
      lastXmlRef.current = undefined;
      handlersRef.current.onTeardown?.();
      const teardown = () => {
        instance.destroy();
        // 所有权守卫：仅当 ref 仍指向本实例才清空——防 StrictMode/乱序清理误杀后继实例
        if (instanceRef.current === instance) instanceRef.current = null;
      };
      const inflight = inflightRef.current;
      if (inflight) {
        // 导入在途：销毁延迟到 settle（在途 destroy 打断导入 = 画布空白根因）。
        // 本实例画布 DOM 若已被后继实例 replaceChildren 摘除，destroy 仅回收内部服务，无 DOM 伤害。
        void inflight.then(() => {
          if (lifecycle.disposed) teardown();
        });
      } else {
        teardown();
      }
    };
  }, []);

  useEffect(() => {
    const instance = instanceRef.current;
    if (!instance) return;
    const key = handlersRef.current.dedupeKey(xml);
    if (lastXmlRef.current === key) return;
    const target = handlersRef.current.resolveXml(xml);
    // null = 等待外部载入：不消费本轮、不记游标（后继同值重渲染仍可触发装载）
    if (target === null) return;
    lastXmlRef.current = key;
    // 取消旗标持有器（同 lifecycle 口径：effect 局部对象属性写，规避 React Compiler
    // immutability 规则的渲染闭包变量重赋值禁令；语义与原仓 cancelled 逐字等同）
    const runState = { cancelled: false };
    const prev = inflightRef.current;
    const run = (prev ?? Promise.resolve())
      .catch(() => undefined)
      .then(() => {
        if (runState.cancelled) return;
        return handlersRef.current
          .importXml(instance, target)
          .then(({ warnings }) => {
            if (runState.cancelled) return;
            zoomFitCanvas(instance);
            handlersRef.current.afterImported?.();
            setImportError(null);
            callbacksRef.current.onImported?.(warnings);
          })
          .catch((error: Error) => {
            if (runState.cancelled) return;
            setImportError(error.message || String(error));
            callbacksRef.current.onImportError?.(error);
          });
      });
    inflightRef.current = run;
    // settle 后清锚：卸载清理据此走同步销毁分支（「在途」语义保持真实；序列化等价——
    // 已 settle 的锚与新链 Promise.resolve() 起点同效）
    void run.then(() => {
      if (inflightRef.current === run) inflightRef.current = null;
    });
    return () => {
      runState.cancelled = true;
    };
  }, [xml]);

  return { containerRef, instanceRef, importError };
}
