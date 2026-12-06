// 会话表单画布页签（/design/modeling/$typeCode/form——FormDesignerPage mount）。
// mount 契约零变化（R14-g 跨路由 mount 边界）：显式 formKey 形参；会话上下文条（sessionBar）
// 由壳层承载——本组件只挂画布本体。
import { FormDesignerPage } from "../../forms/$formKey";
import { useModelingSession } from "../session-context";

export function ModelingSessionFormCanvas() {
  const session = useModelingSession();
  if (session.formKey === null) {
    // 壳层已给未绑定表单的引导空态——此处兜底（直链无绑定表单类型）
    return null;
  }
  return (
    <div
      style={{
        display: "flex",
        flex: "1 1 0%",
        flexDirection: "column",
        height: "100%",
        minHeight: 0,
      }}
    >
      <FormDesignerPage formKey={session.formKey} />
    </div>
  );
}
