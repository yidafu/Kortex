import os, re, json, collections

SRC = os.path.expanduser("~/.agents/skills")
OUT_MD = "/Users/yidafu/github/Kortex2/.workbuddy/skills-index.md"
OUT_JSON = "/Users/yidafu/github/Kortex2/.workbuddy/skills-index.json"

def parse_fm(p):
    txt = open(p, encoding="utf-8", errors="replace").read()
    if not txt.startswith("---"):
        return {}
    m = re.search(r"^---\s*$", txt[3:], re.M)
    fm = txt[3: 3 + m.start()] if m else txt[3:]
    lines = fm.splitlines()
    out, meta, i = {}, {}, 0
    while i < len(lines):
        line = lines[i]
        m1 = re.match(r"^([A-Za-z][\w-]*):\s*(.*)$", line)
        if m1:
            key, val = m1.group(1), m1.group(2).strip()
            if val in ("|", ">", "|-", ">-", "|+", ">+"):
                buf, j = [], i + 1
                while j < len(lines) and (not lines[j].strip() or lines[j].startswith((" ", "\t"))):
                    buf.append(lines[j].strip())
                    j += 1
                sep = "\n" if val.startswith("|") else " "
                out[key] = sep.join(x for x in buf if x) if val.startswith("|") else " ".join(x for x in buf if x)
                i = j
                continue
            out[key] = val.strip('"').strip("'")
            if key == "metadata":
                indent = None
                j = i + 1
                while j < len(lines) and (not lines[j].strip() or lines[j].startswith((" ", "\t"))):
                    m2 = re.match(r"^\s+([\w-]+):\s*(.*)$", lines[j])
                    if m2:
                        meta[m2.group(1)] = m2.group(2).strip().strip('"').strip("'")
                    j += 1
                i = j
                continue
        i += 1
    out["_meta"] = meta
    return out

def clean(s):
    return re.sub(r"\s+", " ", s or "").strip()

def short(d, n=130):
    d = clean(d)
    if not d:
        return "（无 description）"
    first = re.split(r"(?<=[.。！；;])\s", d)[0]
    s = first if 15 <= len(first) <= n else d
    return s if len(s) <= n else s[: n - 1].rstrip() + "…"

OVERRIDE = {
 "archify": "图表与架构绘图", "browser-use": "运维与交付", "debugging-wizard": "工程协作",
 "chaos-engineer": "测试与 QA", "sre-engineer": "运维与交付", "intended-vs-implemented": "产品与需求",
 "shipping-artifacts": "文档与写作", "grammar-check": "文档与写作", "draft-nda": "文档与写作",
 "pdf-to-musicxml": "文档与写作", "skill-change-verification": "工程协作", "kt-pkg-move": "后端与数据",
 "dummy-dataset": "测试与 QA", "ponytail": "工程协作", "atlassian-mcp": "工程协作",
 "wechatide-skill": "前端与 UI", "pre-mortem": "产品与需求", "sprint-plan": "产品与需求",
 "feature-forge": "产品与需求", "value-prop-statements": "产品与需求", "value-proposition": "产品与需求",
 "pm-master": "产品与需求", "pm-image2proto": "前端与 UI", "pm-image2pencil": "前端与 UI",
 "pm-url2proto": "前端与 UI", "space-image2proto": "前端与 UI", "space-url2proto": "前端与 UI", "web-prototype": "前端与 UI",
}

CATS = [
 ("测试与 QA", r"test|testing|^qa|coverage|flaky|e2e|mutation|fixture|mock|edge-case|equivalence|negative-scenario|regression"),
 ("API 与契约", r"^api-|^rest-|^graphql-|openapi|swagger|contract"),
 ("产品与需求", r"brainstorm|beachhead|battlecard|journey|growth-loop|gtm|assumption|interview-script|job-stor|lean-canvas|opportunity|positioning|porter|startup-canvas|persona|segmentation|wwas|^the-fool|okrs|roadmap|prd|requirement|user-stor|prioriti|stakeholder|^product|market|competitor|pricing|^business|strategy|matrix|^pm-|sprint|value-prop|pre-mortem|feature-"),
 ("技术栈专家", r"-pro$|-developer$|-expert$|-specialist$|^rust-|^swift-|^csharp|^django|^fastapi|^flutter|^nextjs|^nestjs|^rails|^spark-|^shopify|^salesforce|^game-|^embedded|^websocket|^cli-developer|^fullstack|^legacy|^kt-|^kotlin|^java|^laravel|^php|^python|^golang|^typescript|^wordpress|^cpp"),
 ("后端与数据", r"spring|jvm|gradle|sql|postgres|database|db-|redis|kafka|jdbc|exposed|migration|schema|backend|moonbit"),
 ("前端与 UI", r"react|vue|angular|css|tailwind|component|frontend|^ui-|design-system|accessib|a11y|responsive|form|figma|pencil|prototype|mini-?program"),
 ("架构与设计", r"architect|design|pattern|ddd|domain|system-design|microservice|monolith|adr|refactor"),
 ("代码评审与质量", r"review|quality|lint|clean|smell|static-analysis|tech-debt|convention|style-guide"),
 ("安全与合规", r"secur|auth|owasp|penetrat|vulnerab|compliance|privacy|gdpr|threat"),
 ("性能与可观测", r"perform|latency|load-|benchmark|profil|observab|logging|monitor|trace|metric|slo"),
 ("AI / Agent", r"^ai-|agent|llm|prompt|rag|^mcp|eval-|embedding|fine-?tun|^arkcli"),
 ("运维与交付", r"docker|kubernetes|k8s|^ci-|^cd-|deploy|pipeline|terraform|infra|release|devops|^sre"),
 ("文档与写作", r"doc|write|writing|readme|changelog|^spec|note|summar"),
 ("数据与分析", r"analy|analytic|^data-|statistic|ab-test|dashboard|report|visuali"),
 ("工程协作", r"^git|commit|branch|merge|^pr-|onboard|handover|estimate|planning|retro|standup|skill-"),
]
META_MAP = {"testing-types": "测试与 QA", "testing-workflows": "测试与 QA", "skill-engineering": "工程协作"}

def cat(dirname, meta_cat):
    d = dirname.lower()
    if dirname in OVERRIDE:
        return OVERRIDE[dirname]
    for c, pat in CATS:
        if re.search(pat, d):
            return c
    return META_MAP.get(meta_cat, "未分类")

items, nested = [], []
for d in sorted(os.listdir(SRC)):
    p = os.path.join(SRC, d, "SKILL.md")
    if os.path.isfile(p):
        fm = parse_fm(p)
        meta = fm.get("_meta", {})
        items.append({"dir": d, "name": fm.get("name") or d, "path": p,
            "description": short(fm.get("description")), "raw": clean(fm.get("description")),
            "category": cat(d, meta.get("category")), "source": meta.get("source", ""),
            "extras": [x for x in ("references","agents","prompts","evals","scripts","output-templates","assets") if os.path.exists(os.path.join(SRC,d,x))]})
    if os.path.isdir(os.path.join(SRC, d)):
        for root, dirs, files in os.walk(os.path.join(SRC, d)):
            if "SKILL.md" in files and os.path.abspath(root) != os.path.abspath(os.path.join(SRC, d)):
                np = os.path.join(root, "SKILL.md")
                fm = parse_fm(np)
                nested.append({"parent": d, "rel": os.path.relpath(root, SRC), "name": fm.get("name") or os.path.basename(root),
                    "path": np, "description": short(fm.get("description"), 90), "raw": clean(fm.get("description"))})

order = [c for c, _ in CATS] + ["图表与架构绘图", "未分类"]
groups = collections.OrderedDict((c, []) for c in order)
for it in items:
    groups.setdefault(it["category"], []).append(it)

L = ["# .agents/skills 技能索引（按需加载）", "",
     f"> 来源 `~/.agents/skills`：**{len(items)}** 个顶层技能 + **{len(nested)}** 个嵌套子技能。每条均含 `name` / `description`。此文件由脚本生成，可重建。", "",
     "## 用法", "",
     "1. 接到任务，先按关键词在本索引（或 `skills-index.json` 的 `raw` 字段）定位候选技能。",
     "2. 只读命中的 `~/.agents/skills/<dir>/SKILL.md` 全文，按其流程执行；**不要批量读取**。",
     "3. `references/`、`agents/`、`prompts/` 等子目录仅在 SKILL.md 明确引用时再展开。",
     "4. 这些技能**不在 WorkBuddy 技能池内**，不参与自动匹配，必须由本索引驱动主动加载。", "",
     "## 分类总览", "", "| 分类 | 数量 |", "| --- | --- |"]
for c, its in groups.items():
    if its:
        L.append(f"| {c} | {len(its)} |")
L.append(f"| （嵌套子技能） | {len(nested)} |")
L.append("")
for c, its in groups.items():
    if not its: continue
    L.append(f"## {c}（{len(its)}）")
    L.append("")
    L.append("| 技能 | 说明 |")
    L.append("| --- | --- |")
    for it in sorted(its, key=lambda x: x["name"]):
        L.append(f"| `{it['name']}` | {it['description'].replace('|', chr(92)+'|')} |")
    L.append("")
L.append(f"## 嵌套子技能（{len(nested)}）")
L.append("")
L.append("父技能内部的子技能，路径为 `~/.agents/skills/<rel>/SKILL.md`，通常由父技能的 SKILL.md 调度，不单独触发。")
L.append("")
L.append("| 子技能 | 父技能 | 说明 |")
L.append("| --- | --- | --- |")
for it in sorted(nested, key=lambda x: x["rel"]):
    L.append(f"| `{it['name']}` | `{it['parent']}` | {it['description'].replace('|', chr(92)+'|')} |")
L.append("")
open(OUT_MD, "w", encoding="utf-8").write("\n".join(L))
json.dump({"skills": items, "nested": nested}, open(OUT_JSON, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
print("top:", len(items), "nested:", len(nested))
for c, its in groups.items():
    if its: print(f"  {c}: {len(its)}")
