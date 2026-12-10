// 流程画布适配器测试：钉住「端口 → 契约端点」的映射（路径 / 幂等头 / CAS 载荷 / 校验入参）。
// 画布本体契约见 @kortex/flow-canvas 的包内测试；这里只验传输层，不重复渲染画布。
import { stubFetch, type StubFetchHandle } from "@kortex/test-utils/stub-fetch";
import { afterEach, describe, expect, it } from "vitest";
import { flowCanvasApi } from "./flow-canvas-api";

const envelope = (data: unknown) => ({
  status: 200,
  body: { code: 0, message: "OK", data, traceId: "test" },
});

let stub: StubFetchHandle | undefined;

afterEach(() => {
  stub?.restore();
  stub = undefined;
});

describe("flowCanvasApi（流程画布端口 → 契约端点）", () => {
  it("saveDraft：PUT /process-definitions/{defKey}/draft 携 CAS 载荷，回传下一次游标", async () => {
    stub = stubFetch();
    stub.on("PUT", /\/api\/process-definitions\/std-approval\/draft$/, () =>
      envelope({ draftVersionNo: 7 }),
    );

    const result = await flowCanvasApi.saveDraft({
      defKey: "std-approval",
      bpmnXml: "<xml/>",
      draftVersionNo: 3,
    });

    const put = stub.calls.find((call) => call.method === "PUT");
    if (put === undefined) throw new Error("PUT draft 未发出");
    expect(put.url).toContain("/api/process-definitions/std-approval/draft");
    expect(put.body).toEqual({ bpmnXml: "<xml/>", draftVersionNo: 3 });
    expect(result.draftVersionNo).toBe(7);
  });

  it("publish：POST publish 直携 bpmnXml + Idempotency-Key，结果归一为端口形态", async () => {
    stub = stubFetch();
    stub.on("POST", /\/api\/process-definitions\/std-approval\/publish$/, () =>
      envelope({
        published: true,
        version: 2,
        issues: [],
        irHash: "hash",
        firstPublish: false,
        hasInFlightInstances: false,
      }),
    );

    const result = await flowCanvasApi.publish({
      defKey: "std-approval",
      bpmnXml: "<xml/>",
      idempotencyKey: "idem-1",
    });

    const post = stub.calls.find((call) => call.method === "POST");
    if (post === undefined) throw new Error("POST publish 未发出");
    expect(post.url).toContain("/api/process-definitions/std-approval/publish");
    expect(post.body).toEqual({ bpmnXml: "<xml/>" });
    expect(post.headers["idempotency-key"]).toBe("idem-1");
    expect(result).toEqual({ published: true, version: 2, issues: [] });
  });

  it("validate：POST validate 携当前画布 XML，issue 明细原样回传", async () => {
    stub = stubFetch();
    stub.on("POST", /\/api\/process-definitions\/std-approval\/validate$/, () =>
      envelope({
        valid: false,
        issues: [
          {
            checkId: "V4_CONDITION_SYNTAX",
            level: "ERROR",
            fieldKey: "flow_gw_approved",
            message: "语法不合法",
          },
        ],
      }),
    );

    const validate = flowCanvasApi.validate;
    if (validate === undefined) throw new Error("适配器未提供 validate 端口");
    const result = await validate({ defKey: "std-approval", bpmnXml: "<xml/>" });

    const post = stub.calls.find((call) => call.method === "POST");
    if (post === undefined) throw new Error("POST validate 未发出");
    expect(post.url).toContain("/api/process-definitions/std-approval/validate");
    expect(post.body).toEqual({ bpmnXml: "<xml/>" });
    expect(result.issues.map((issue) => issue.message)).toEqual(["语法不合法"]);
  });
});
