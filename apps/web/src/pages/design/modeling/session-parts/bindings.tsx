// 会话绑定总览页签（/design/modeling/$typeCode/bindings——只读矩阵投影，复用 BindingOverview）。
import { BindingOverview } from "../components/binding-overview";
import { useModelingSession } from "../session-context";

export function ModelingSessionBindings() {
  const session = useModelingSession();
  return (
    <BindingOverview
      fields={session.fields}
      bindings={session.bindings}
      onOpenDesigner={session.openDesigner}
    />
  );
}
