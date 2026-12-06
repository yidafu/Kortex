// 会话概览页签（/design/modeling/$typeCode plain 路由——类型卡 + 绑定总览只读投影）。
import { useNavigate } from "@tanstack/react-router";
import { BindingOverview } from "../components/binding-overview";
import { TypeCard } from "../components/type-card";
import { useModelingSession } from "../session-context";

export function ModelingSessionOverview() {
  const navigate = useNavigate();
  const session = useModelingSession();
  return (
    <div style={{ display: "flex", flexDirection: "column", gap: 12 }}>
      <TypeCard
        typeCode={session.typeCode}
        typeName={session.typeName}
        crumb={session.ancestorsLabel}
        prefix={session.prefix}
        status={session.typeStatus}
        boundForm={session.boundForm}
        onOpenDesigner={session.openDesigner}
        onOpenFlow={() => {
          // 流程画布页签锚（路由化页签——深链文本转页签跳转）
          void navigate({ href: `/design/modeling/${session.typeCode}/flow` });
        }}
      />
      <BindingOverview
        fields={session.fields}
        bindings={session.bindings}
        onOpenDesigner={session.openDesigner}
      />
    </div>
  );
}
