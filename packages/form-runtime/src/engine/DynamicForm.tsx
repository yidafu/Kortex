/**
 * 动态表单渲染器（FE §8 唯一入口 Facade）：渲染包 → TanStack Form 状态机 ×
 * widget 映射渲染 × 结构化联动解释 × 提交集构造。三个视角（发起/办理/回看）复用
 * 同一管线，视角语义由渲染包携带（FE §8.4），本组件不做视角特判。
 *
 * 职责边界：本组件只产出规范化 SubmitPayload 并回调 onSubmit——网络提交与幂等键
 * 注入由应用层经 api-client 承担；422xx 字段错误经 helpers.setFieldErrors 回显到
 * 对应字段（FE §5.3）。内置提交链直接消费 runSubmitPipeline（oracle 锚：headless
 * 双链产物构造性一致，§3.7.4）。
 *
 * 宿主定制分级（§3.7）：L1 钩子族 H1–H4（onReady/beforeSubmit/onSubmit/onValuesChange/
 * valueGuards——钩子零特权，值域单一入口 = 渲染包、数据规则权威 = 服务端、载荷权威 =
 * 提交管线、声明面 = 宿主代码）；L2 = 叠加注册表 + ports；L3 = headless（本组件不挂载，
 * 宿主以 runSubmitPipeline + 纯函数面自建）。
 */

import {
  useEffect,
  useImperativeHandle,
  useMemo,
  useRef,
  useState,
  type ReactNode,
  type Ref,
} from "react";
import type { FieldValues } from "../condition/evaluate";
import type { DictItem, RenderPackage } from "../contract/schema";
import type { SubmitPayload } from "../contract/submit";
import type {
  FileTransferPort,
  PickerKind,
  PickerOption,
  PickerOptionsPort,
  WidgetRegistry,
} from "../contract/widget-contract";
import type { DictBatchLoader, DictLoader } from "../dict/dict";
import { message } from "../messages";
import { runSubmitPipeline } from "../pipeline/submit-pipeline";
import type { DefaultWidgetMap } from "../registry/form-meta";
import { useKortexForm } from "./form-instance";
import { FormBody } from "./form-body";
import { useSubmitLock } from "./submit-lock";
import { collectDictKeys, initialValues } from "./render-package";

/** 422xx 字段错误条目（api-client extractFieldErrors 产物形态；宿主映射后传入） */
export interface FieldError {
  field: string;
  message: string;
}

export interface SubmitHelpers {
  /** 422xx 字段错误回显（api-client 字段错误提取产物直接传入） */
  setFieldErrors: (errors: readonly FieldError[]) => void;
}

/** 命令句柄（ref 经 React 19 ref-as-prop 传入）：外部提交触发（底部固定操作条） */
export interface DynamicFormHandle {
  /** 与内置提交按钮同一管线：在途锁 → H2 守卫 → 管线 → H3 */
  submit: () => void;
}

/**
 * 输入拦截（H4b）：主表 fieldKey 粒度同步守卫，先于状态落定运行——
 * `{value}` 变换后落状态 / `{reject}` 拒绝且原值不落（文案走字段级错误展示通道）。
 */
export type ValueGuard = (ctx: {
  next: unknown;
  prev: unknown;
}) => { value: unknown } | { reject: string };

export interface DynamicFormProps {
  /**
   * 渲染包。表单值域的重置契约（FE-PKG-06）：TanStack Form 的 defaultValues 非响应，
   * 本组件以渲染包身份（bindingRef × formRef 六元组）diff 触发 form.reset——同挂载点
   * 切流程节点/换表单版本（切任务、换单据、重发渲染包）时，表单值、审批意见与错误态
   * 整体重置为新包初值；身份不变的重拉（pkg 引用变、六元组不变）不重置、保留在填值。
   * 宿主侧仍建议以业务键（taskId/businessKey）作 React key 强制重挂，与本契约双保险。
   */
  pkg: RenderPackage;
  /** 内置注册表之上的叠加映射（应用级/插件自定义 widget，键优先于内置） */
  widgetRegistry?: WidgetRegistry;
  /** dataType 默认组件映射（form-meta default_for 投影；真相唯一源 = 后端注册表） */
  defaultWidgets?: DefaultWidgetMap;
  /** 字典项加载器（未提供时字典字段按无选项降级渲染） */
  dictLoader?: DictLoader;
  /** 字典批量加载器（四查法第四查；提供时预取优先走批量单请求） */
  dictBatchLoader?: DictBatchLoader;
  /** 选人/组织/区域选项加载端口（未提供时选项供给类组件按不透明业务键降级，D13） */
  pickerLoader?: PickerOptionsPort;
  /** 文件传输端口（未提供时附件字段按只读清单降级渲染） */
  fileTransfer?: FileTransferPort;
  /** H1 初始化：装载 + 身份 reset 完成后回调一次；通知型，零注入权 */
  onReady?: () => void;
  /** H2 提交前守卫：管线前 async veto；false = 中止（锁释放、不进管线不出网） */
  beforeSubmit?: (ctx: { values: FieldValues }) => boolean | Promise<boolean>;
  /** H3 提交动作：载荷 = 管线产物规范化提交集；网络传输宿主管 */
  onSubmit?: (payload: SubmitPayload, helpers: SubmitHelpers) => void | Promise<void>;
  /** H4a 值变化通知（联动试算 / 草稿暂存消费位） */
  onValuesChange?: (values: FieldValues) => void;
  /** H4b 输入拦截（主表 fieldKey 粒度同步守卫，先于状态落定运行） */
  valueGuards?: Record<string, ValueGuard>;
  submitLabel?: string;
  /** 缺省 = 非 HISTORY 视角显示 */
  showSubmit?: boolean;
  /**
   * 审批意见工具条插槽（办理页：常用语 chips / 附件等），渲染在意见输入框下方；
   * insertComment 将片段追加进当前意见（空意见直接落入，非空以空格衔接）。
   */
  commentToolbar?: (helpers: { insertComment: (text: string) => void }) => ReactNode;
  /** 命令句柄（React 19 ref-as-prop）：宿主经 ref.submit() 触发外部提交 */
  ref?: Ref<DynamicFormHandle>;
  className?: string;
}

/* ---------- 渲染器 ---------- */

/** picker 选项预取的固定类别（person/org/region 一次拉取；区域集较大时应用层端口内自缓存） */
const PICKER_KINDS: PickerKind[] = ["person", "org", "region"];

export function DynamicForm(props: DynamicFormProps) {
  const {
    pkg,
    widgetRegistry,
    defaultWidgets,
    dictLoader,
    dictBatchLoader,
    pickerLoader,
    fileTransfer,
    beforeSubmit,
    onSubmit,
    onValuesChange,
    valueGuards,
    submitLabel,
    className,
    ref,
  } = props;
  const submitText = submitLabel ?? message("common.submit");
  const showSubmit = props.showSubmit ?? pkg.nodeContext.viewMode !== "HISTORY";
  const commentCtx = pkg.nodeContext.comment;

  const initial = useMemo(() => {
    // H4b 输入拦截不参与初值（值域单一入口 = 渲染包；守卫只在输入链运行）
    return initialValues(pkg);
  }, [pkg]);
  const form = useKortexForm(initial);
  const [serverErrors, setServerErrors] = useState<Record<string, string>>({});
  const [comment, setComment] = useState("");
  const [commentError, setCommentError] = useState<string | null>(null);
  // FE-PKG-06：渲染包身份 diff → reset（契约见 DynamicFormProps.pkg JSDoc）。
  // TanStack Form defaultValues 一次性消费，pkg 引用变化本身不重算值域；只有身份
  // 六元组真变化（换节点/换表单版本）才重置，同时清审批意见与错误态（旧表单的错误
  // 不指向新表单字段）。
  const pkgIdentity = [
    pkg.bindingRef.processDefKey,
    pkg.bindingRef.processVersion,
    pkg.bindingRef.nodeKey,
    pkg.formRef.formKey,
    pkg.formRef.formVersion,
    pkg.formRef.schemaVersion,
  ].join(":");
  const identityRef = useRef(pkgIdentity);
  const readyRef = useRef(false);
  useEffect(() => {
    if (identityRef.current === pkgIdentity) return;
    identityRef.current = pkgIdentity;
    form.reset(initial);
    setServerErrors({});
    setComment("");
    setCommentError(null);
  }, [form, initial, pkgIdentity]);
  const dictItemsRef = useRef<Record<string, DictItem[]>>({});
  const pickerOptionsRef = useRef<Partial<Record<PickerKind, PickerOption[]>>>({});
  // 选项供给截断标记（FE-PKG-09：端口 supplyTruncated → 组件空结果文案区分）
  const pickerTruncatedRef = useRef<Partial<Record<PickerKind, boolean>>>({});
  // 字典/选项加载完成的重渲信号（*_Ref 是可变引用，需要独立 state 触发重渲）
  const [, setLoadTick] = useState(0);

  // H1 onReady：装载 + 身份 reset 完成后回调一次（通知型）
  useEffect(() => {
    if (readyRef.current) return;
    readyRef.current = true;
    props.onReady?.();
  }, [props]);

  // 字典项预取：批量端口优先（四查法第四查，单请求）；否则逐键拉取
  // （失败按无选项降级，不阻塞表单）。取消标记以对象属性承载——let 重赋值会触发
  // react-hooks immutability 规则（React Compiler 语义下渲染后重赋值不一致）。
  useEffect(() => {
    const state = { cancelled: false };
    if (dictBatchLoader) {
      const missing = collectDictKeys(pkg).filter((key) => !(key in dictItemsRef.current));
      if (missing.length === 0) return;
      void dictBatchLoader(missing)
        .then((items) => {
          if (state.cancelled) return;
          for (const [key, list] of Object.entries(items)) dictItemsRef.current[key] = list;
          setLoadTick((tick) => tick + 1);
        })
        .catch(() => undefined);
      return () => {
        state.cancelled = true;
      };
    }
    if (!dictLoader) return;
    const missing = collectDictKeys(pkg).filter((key) => !(key in dictItemsRef.current));
    if (missing.length === 0) return;
    void Promise.all(
      missing.map(async (key): Promise<readonly [string, DictItem[]]> => [
        key,
        await dictLoader(key),
      ]),
    )
      .then((pairs) => {
        if (state.cancelled) return;
        for (const [key, items] of pairs) dictItemsRef.current[key] = items;
        setLoadTick((tick) => tick + 1);
      })
      .catch(() => undefined);
    return () => {
      state.cancelled = true;
    };
  }, [dictLoader, dictBatchLoader, pkg]);

  // 选人/组织/区域选项预取（失败按无选项降级；端口未注入则组件走不透明键降级）
  useEffect(() => {
    if (!pickerLoader) return;
    const missing = PICKER_KINDS.filter((kind) => !(kind in pickerOptionsRef.current));
    if (missing.length === 0) return;
    const state = { cancelled: false };
    void Promise.all(
      missing.map(async (kind): Promise<readonly [PickerKind, PickerOption[]]> => [
        kind,
        await pickerLoader(kind),
      ]),
    )
      .then((pairs) => {
        if (state.cancelled) return;
        for (const [kind, options] of pairs) {
          pickerOptionsRef.current[kind] = options;
          pickerTruncatedRef.current[kind] = pickerLoader.supplyTruncated?.(kind) ?? false;
        }
        setLoadTick((tick) => tick + 1);
      })
      .catch(() => undefined);
    return () => {
      state.cancelled = true;
    };
  }, [pickerLoader]);

  const clearFieldError = (key: string) => {
    setServerErrors((prev) => {
      if (!(key in prev)) return prev;
      const next = { ...prev };
      delete next[key];
      return next;
    });
  };

  const setFieldError = (key: string, error: string) => {
    setServerErrors((prev) => ({ ...prev, [key]: error }));
  };

  // 提交防重锁（FE-PKG-01）：幂等键每请求各带新 UUIDv7，服务端对双击会落两条不可分辨
  // 的记录——前端在途锁是唯一防线。内置提交按钮与外部 ref.submit() 命令通道共用同一把锁。
  const { locking, run } = useSubmitLock();

  const handleSubmit = () =>
    run(async () => {
      const values = form.state.values as FieldValues;
      // H2 提交前守卫（veto = 锁释放即返回，宿主自持提示）
      if (beforeSubmit && !(await beforeSubmit({ values }))) return;
      // 内置管线（oracle 锚：与 runSubmitPipeline headless 链构造性一致）
      const result = runSubmitPipeline(pkg, values, {
        comment: comment.trim() === "" ? undefined : comment,
      });
      const commentMissing = commentCtx?.required === true && comment.trim() === "";
      setCommentError(commentMissing ? message("formRuntime.commentRequired") : null);
      if (!result.ok) {
        setServerErrors(result.issues);
        return;
      }
      if (commentMissing) return;
      setServerErrors({});
      await onSubmit?.(result.payload, {
        setFieldErrors: (errors) => {
          const map: Record<string, string> = {};
          for (const item of errors) map[item.field] = item.message;
          setServerErrors(map);
        },
      });
    });

  // 外部提交句柄：每次渲染重建（闭包含最新 comment/校验状态，useImperativeHandle 官方通道）
  useImperativeHandle(ref, () => ({
    submit: () => {
      void handleSubmit();
    },
  }));

  const insertComment = (text: string) => {
    setComment((prev) => (prev.trim() === "" ? text : `${prev} ${text}`));
  };

  // H4b 输入拦截：值变化经守卫链变换/拒绝（先于状态落定运行——FieldBlock 的
  // onChange 通道消费；readonly/disabled 字段不产生输入事件，守卫无旁路）。
  const applyGuard = (
    key: string,
    next: unknown,
  ): { ok: true; value: unknown } | { ok: false; error: string } => {
    const guard = valueGuards?.[key];
    if (!guard) return { ok: true, value: next };
    const prev = (form.state.values as FieldValues)[key];
    const verdict = guard({ next, prev });
    if ("reject" in verdict) return { ok: false, error: verdict.reject };
    return { ok: true, value: verdict.value };
  };

  return (
    <form
      className={className}
      noValidate
      onSubmit={(event) => {
        event.preventDefault();
        void handleSubmit();
      }}
    >
      <form.Subscribe selector={(state) => state.values}>
        {(values) => (
          <FormBody
            pkg={pkg}
            form={form}
            values={(values ?? {}) as FieldValues}
            widgetRegistry={widgetRegistry}
            defaultWidgets={defaultWidgets}
            dictItems={dictItemsRef.current}
            pickerOptions={pickerLoader ? pickerOptionsRef.current : undefined}
            pickerSupplyTruncated={pickerLoader ? pickerTruncatedRef.current : undefined}
            fileTransfer={fileTransfer}
            serverErrors={serverErrors}
            onValuesChange={onValuesChange}
            onClearError={clearFieldError}
            applyGuard={applyGuard}
            onFieldError={setFieldError}
          />
        )}
      </form.Subscribe>
      {commentCtx && (
        <div data-kx-field="comment" data-kx-comment="">
          <label>
            {message("common.approvalComment")}
            {commentCtx.required && (
              <span aria-hidden="true" data-kx-required="">
                *
              </span>
            )}
          </label>
          <textarea
            rows={3}
            value={comment}
            disabled={pkg.nodeContext.viewMode === "HISTORY"}
            aria-label={message("common.approvalComment")}
            onChange={(event) => setComment(event.currentTarget.value)}
          />
          {commentError && (
            <div role="alert" data-kx-error="comment">
              {commentError}
            </div>
          )}
          {props.commentToolbar && (
            <div data-kx-comment-toolbar="">{props.commentToolbar({ insertComment })}</div>
          )}
        </div>
      )}
      {showSubmit && onSubmit && (
        <button type="submit" disabled={locking} data-kx-submit="">
          {submitText}
        </button>
      )}
    </form>
  );
}
