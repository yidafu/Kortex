// /design/modeling/$typeCode 路由包装（params → 会话页 props；工作台本体 = ./index）。
import { useParams } from "@tanstack/react-router";
import { ModelingWorkbenchPage } from "./index";

export function ModelingTypeSessionPage() {
  const { typeCode } = useParams({ from: "/design/modeling/$typeCode" });
  return <ModelingWorkbenchPage typeCode={typeCode} />;
}
