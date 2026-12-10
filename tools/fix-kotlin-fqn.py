#!/usr/bin/env python3
"""清理 Kotlin 源码里的全限定类名（FQN）：先 import，再用短名。

口径 = 「必须继承的架构规则 6 · Kotlin 禁止全限定类名」。
把代码位置上的 ``dev.yidafu.kortex.x.Y.z`` 改写为 ``Y.z``，并在文件头补 ``import dev.yidafu.kortex.x.Y``。

安全边界（宁可不改，不可改错）——任何拿不准的点进「待人工」清单，不硬改：

1. 只动**代码位置**。行注释 / 块注释（Kotlin 可嵌套）/ 字符串与原始串字面量 / 反引号标识符
   （测试方法名里写「ActorContext 传播」这类字样不是代码引用）由显式栈词法扫描屏蔽；
   ``import`` / ``package`` 行整行跳过。KDoc 里的 FQN 链接是合法写法，不清理。
2. 链切分：点号链前缀必须全为小写包名段，第一个首字母大写段视为顶层类型（导它，后续成员链原样保留）。
   全小写链（包级函数 / 顶层属性）只在**包索引**命中时才认；包索引 = 仓内 package 声明 +
   仓内 import 的全部真前缀 + EXTRA_PACKAGES。像 ``org.messages.map``（变量名叫 org）这种不在索引里的
   一律不猜，报 unresolved。
3. 跨行拆分的链（``pkg.`` 换行 ``.Name``）同样处理：把顶层类型上提到包所在列，包文本与换行折行一起删掉。
4. 冲突即跳过并上报——Kotlin 里显式 import 的解析优先级高于同包声明、星号导入与默认导入，
   直接加 import 可能悄悄改到文件里其它裸短名的解析。四类冲突：短名已被别的 FQN 显式导入；
   同文件内两个不同 FQN 争用同一短名；本文件 / 同包已有同名顶层声明；文件里存在来源不明的裸短名。
   java.lang 与 kotlin.* 默认导入面例外——裸名本来就指向同一个类型，直接缩。真冲突按仓规人工改别名 import。
5. 文件已写 ``import a.b.C as D`` 时改用 D，不再补一条重复 import。

import 落位按 .editorconfig 的 ``ij_kotlin_imports_layout = *,java.,javax.,kotlin.`` 就近插入，
最终顺序与格式仍由 ``./gradlew ktlintCheck`` / ``ktlintFormat`` 门禁裁决。

卡门口径（``--check``，已挂 ``./gradlew fqnCheck`` 并进 ``check`` 链）：
代码位置上还剩「本可 import 成短名」的点号链即红；确要留的写进 ``config/fqn/allowlist.txt``
（``路径 :: 点号链 :: 理由``，逐条给理由）。棘轮同 500 行预算门禁——**清单里失效的条目也红**，
防例外只增不减。注释 / KDoc / 字符串里的 FQN 提及不算违规（那不是代码引用）。

用法：
    python tools/fix-kotlin-fqn.py --check               # 门禁口径：有残留即非零退出
    python tools/fix-kotlin-fqn.py                       # 全仓报告（只读）
    python tools/fix-kotlin-fqn.py --apply               # 落盘改写
    python tools/fix-kotlin-fqn.py --paths kortex-flow   # 按路径子串分批
    python tools/fix-kotlin-fqn.py --report fqn.txt      # 报告写文件
"""

from __future__ import annotations

import argparse
import os
import re
import sys
from pathlib import Path

EXCLUDE_DIRS = {
    ".git", ".gradle", ".gradle-local", ".idea", ".kotlin", ".docusaurus",
    "build", "node_modules", "dist", "out", "coverage",
    # .agents/worktrees 下是 git worktree 检出副本：同一份源码的另一份，不得二次改写
    ".agents",
}

# 包级函数 / 顶层属性的宿主包：仓内 import 前缀推不出来的（没被 import 过、只以 FQN 出现）在此登记
EXTRA_PACKAGES = {
    "kotlin.math",
    "kotlin.time",
}

# JVM/Kotlin 默认导入面：裸名与 FQN 指向同一类型，缩短短名不改语义
DEFAULT_IMPORT_PACKAGES = {
    "java.lang", "kotlin", "kotlin.annotation", "kotlin.collections",
    "kotlin.comparisons", "kotlin.io", "kotlin.ranges", "kotlin.sequences", "kotlin.text",
}

PKG_DECL = re.compile(r"^\s*package\s+([A-Za-z_][\w.]*)\s*$", re.M)
# 顶层声明名（同名冲突判定用）。fun / val 必须跳过扩展接收者：`fun JsonElement?.primitiveContent()`
# 声明的名字是 primitiveContent——把接收者类型当同名声明会误报一片、把能改的点全跳过。
_MODS = (
    r"(?:public\s+|internal\s+|private\s+|abstract\s+|open\s+|sealed\s+|data\s+|enum\s+|annotation\s+"
    r"|value\s+|inline\s+|operator\s+|infix\s+|suspend\s+|external\s+|expect\s+|actual\s+)*"
)
_TOP_HEAD = r"^(?:@\w+(?:\([^)]*\))?\s*)*" + _MODS
TOP_DECL = re.compile(
    _TOP_HEAD + r"(?:class|interface|object|typealias)\s+(?P<cls>[A-Za-z_]\w*)"
    r"|" + _TOP_HEAD + r"(?:fun|val|var)\s+(?:<[^>]*>\s*)?(?P<fn>[^\s(=:]+)",
    re.M,
)


def decl_names(text: str) -> set[str]:
    out: set[str] = set()
    for m in TOP_DECL.finditer(text):
        token = m.group("cls") or m.group("fn")
        if token:
            out.add(token.split(".")[-1].rstrip("?"))
    return out
IMPORT_LINE = re.compile(r"^import\s+([\w.]+)((?:\s+as\s+\w+)?)\s*$")
# 至少三段的点号链（两段 Foo.Bar 不是 FQN），左右不得粘着标识符字符
CHAIN = re.compile(r"(?<![A-Za-z0-9_$.])(?:[A-Za-z_][A-Za-z0-9_]*\.){2,}[A-Za-z_][A-Za-z0-9_]*(?![A-Za-z0-9_$])")
# 跨行续写的成员段：允许 . 前后有空白（含换行）
NEXT_SEG = re.compile(r"\s*\.\s*([A-Za-z_][A-Za-z0-9_]*)")
IMPORTS_LAYOUT = ["*", "java.", "javax.", "kotlin."]


# ---------------------------------------------------------------- 词法扫描
def mask_non_code(text: str) -> bytearray:
    """与 text 等长的掩码：1 = 代码位置，0 = 注释 / 字面量 / 反引号标识符内容。

    Kotlin 块注释可嵌套、字符串模板 ``${}`` 内又是代码、反引号标识符里可以随便写点号，
    所以用显式栈扫描，不用正则。
    """
    n = len(text)
    mask = bytearray(b"1") * n

    def blank(a: int, b: int) -> None:
        for j in range(a, b):
            mask[j] = 0

    i = 0
    stack: list[list] = [["code", 0]]  # ['code', brace_depth] | ['str'] | ['raw']
    while i < n:
        top = stack[-1]
        kind = top[0]
        if kind == "code":
            if text.startswith("//", i):
                j = text.find("\n", i)
                j = n if j < 0 else j
                blank(i, j)
                i = j
            elif text.startswith("/*", i):
                j, depth = i + 2, 1
                while j < n and depth:
                    if text.startswith("/*", j):
                        depth += 1
                        j += 2
                    elif text.startswith("*/", j):
                        depth -= 1
                        j += 2
                    else:
                        j += 1
                blank(i, j)
                i = j
            elif text.startswith('"""', i):
                blank(i, i + 3)
                i += 3
                stack.append(["raw"])
            elif text[i] == "`":
                j = text.find("`", i + 1)
                j = n if j < 0 else j + 1
                blank(i + 1, j)  # 反引号定界符留着，内容整体屏蔽
                i = j
            elif text[i] == '"':
                blank(i, i + 1)
                i += 1
                stack.append(["str"])
            elif text[i] == "'":
                j = i + 1
                while j < n:
                    if text[j] == "\\":
                        j += 2
                        continue
                    if text[j] == "'":
                        j += 1
                        break
                    j += 1
                blank(i, min(j, n))
                i = min(j, n)
            elif text.startswith("${", i):
                blank(i, i + 2)
                i += 2
                stack.append(["code", 0])
            elif text[i] == "{":
                top[1] += 1
                i += 1
            elif text[i] == "}":
                if len(stack) > 1 and top[1] == 0:
                    blank(i, i + 1)
                    stack.pop()
                    i += 1
                else:
                    top[1] = max(0, top[1] - 1)
                    i += 1
            else:
                i += 1
        elif kind == "str":
            if text[i] == "\\":
                blank(i, min(i + 2, n))
                i += 2
            elif text.startswith("${", i):
                blank(i, i + 2)
                i += 2
                stack.append(["code", 0])
            elif text[i] == '"':
                blank(i, i + 1)
                i += 1
                stack.pop()
            elif text[i] == "\n":
                stack.pop()  # 非原始串不跨行：解析异常时保守退回 code
            else:
                blank(i, i + 1)
                i += 1
        else:  # raw
            if text.startswith('"""', i):
                blank(i, i + 3)
                i += 3
                stack.pop()
            elif text.startswith("${", i):
                blank(i, i + 2)
                i += 2
                stack.append(["code", 0])
            else:
                blank(i, i + 1)
                i += 1
    return mask


def blanked(text: str, mask: bytearray) -> str:
    """非代码位置折成空格（换行保留），偏移量与原文件严格一致。"""
    return "".join(
        ch if mask[idx] else ("\n" if ch == "\n" else " ") for idx, ch in enumerate(text)
    )


def masked_code(text: str) -> str:
    """屏蔽注释 / 字面量 / 反引号内容，import 与 package 行保留（包名要从这里读）。"""
    return blanked(text, mask_non_code(text))


def scan_body(text: str) -> str:
    """再屏蔽 import / package 行：那里的点号链是声明本体，不是待清理对象。"""
    body = masked_code(text)
    chars = list(body)
    for line_start in line_starts(body):
        line_end = body.find("\n", line_start)
        line_end = len(body) if line_end < 0 else line_end
        stripped = body[line_start:line_end].strip()
        if stripped.startswith("import ") or stripped.startswith("package "):
            for j in range(line_start, line_end):
                chars[j] = " "
    return "".join(chars)


def line_starts(text: str) -> list[int]:
    return [0] + [i + 1 for i, ch in enumerate(text) if ch == "\n"]


def load(f: Path) -> tuple[str, str] | None:
    """读文件：返回 (统一为 \\n 的文本, 原文件换行风格)。

    工作树是 core.autocrlf=true 的 CRLF 检出，改写必须原样写回 CRLF，
    不然一次重构把整仓文件行尾都翻了。
    """
    try:
        raw = f.read_bytes().decode("utf-8")
    except (UnicodeDecodeError, OSError):
        return None
    newline = "\r\n" if "\r\n" in raw else "\n"
    return raw.replace("\r\n", "\n"), newline


def read(f: Path) -> str | None:
    """建包索引用的读取：剥掉 BOM。

    BOM 会让 ``^package`` 匹配不上，带 BOM 的文件对整个包索引隐形（自检踩到）。
    改写路径不经这里——那边由 main 保留并原样写回 BOM。
    """
    got = load(f)
    if not got:
        return None
    text = got[0]
    return text[1:] if text.startswith("\ufeff") else text


# ---------------------------------------------------------------- 包索引
def collect_files(root: Path) -> list[Path]:
    out: list[Path] = []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if d not in EXCLUDE_DIRS)
        out.extend(Path(dirpath) / fn for fn in filenames if fn.endswith(".kt"))
    return [f for f in out if "src" in f.parts]


def build_index(files: list[Path]) -> tuple[set[str], dict[str, set[str]], set[str]]:
    """(包名全集, 包 → 顶层声明名, 出现过的包根)。

    包名来源 = 仓内 package 声明 ∪ 仓内 import 的全部真前缀 ∪ EXTRA_PACKAGES。
    「import 真前缀」这一步是关键：仓里只要 import 过一次 ``kotlinx.serialization.json.put``，
    ``kotlinx.serialization.json`` 就是已确证的包，别处以 FQN 写它的包级函数才敢认。
    """
    packages: set[str] = set(EXTRA_PACKAGES)
    decls: dict[str, set[str]] = {}
    roots: set[str] = set()
    texts = {f: read(f) for f in files}
    for f, text in texts.items():
        if text is None:
            continue
        body = masked_code(text)
        for line in body.splitlines():
            stripped = line.strip()
            if not stripped.startswith("import ") or stripped.endswith(".*"):
                continue
            path = stripped[len("import ") :].strip().split(" as ")[0].strip()
            parts = path.split(".")
            roots.add(parts[0])
            for k in range(1, len(parts)):  # 真前缀：末段可能是类 / 函数，不当包
                packages.add(".".join(parts[:k]))
        own = PKG_DECL.search(body)
        if not own:
            continue
        pkg = own.group(1)
        parts = pkg.split(".")
        for k in range(1, len(parts) + 1):
            packages.add(".".join(parts[:k]))
        roots.add(parts[0])
        decls.setdefault(pkg, set()).update(decl_names(scan_body(text)))
    return packages, decls, roots


# ---------------------------------------------------------------- 单文件改写
def analyze(text: str, packages: set[str], decls: dict[str, set[str]], roots: set[str], allow: frozenset[str] = frozenset()):
    """返回 (新文本 | None, 已改写清单, 待人工清单, 例外命中清单)。

    ``allow`` = 本文件在 config/fqn/allowlist.txt 里登记的点号链：既不改写，也不算违规。
    """
    body = scan_body(text)
    own_m = PKG_DECL.search(masked_code(text))
    own_pkg = own_m.group(1) if own_m else ""

    imports: dict[str, str] = {}  # 文件内可用名 → FQN
    fqn_to_name: dict[str, str] = {}  # FQN → 文件内可用名（别名优先）
    star_pkgs: list[str] = []
    for line in masked_code(text).splitlines():
        stripped = line.strip()
        if stripped.startswith("import ") and stripped.endswith(".*"):
            star_pkgs.append(stripped[len("import ") : -2])
            continue
        m = IMPORT_LINE.match(stripped)
        if not m:
            continue
        fqn, alias = m.group(1), m.group(2).strip()
        name = alias[len("as ") :].strip() if alias else fqn.split(".")[-1]
        imports.setdefault(name, fqn)
        fqn_to_name.setdefault(fqn, name)

    file_decls = decl_names(body)
    same_pkg_decls = decls.get(own_pkg, set())

    matches = list(CHAIN.finditer(body))
    in_chain = bytearray(len(body))
    for m in matches:
        for j in range(m.start(), m.end()):
            in_chain[j] = 1
    bare_cache: dict[str, int] = {}

    def bare_uses(name: str) -> int:
        """不在任何点号链内部的裸短名出现次数（判定「补 import 会不会改到别的符号解析」）。"""
        if name not in bare_cache:
            pat = re.compile(r"(?<![A-Za-z0-9_$.])" + re.escape(name) + r"(?![A-Za-z0-9_$])")
            bare_cache[name] = sum(1 for m in pat.finditer(body) if not in_chain[m.start()])
        return bare_cache[name]

    starts = line_starts(body)

    def line_of(pos: int) -> int:
        lo, hi = 0, len(starts) - 1
        while lo < hi:
            mid = (lo + hi + 1) // 2
            if starts[mid] <= pos:
                lo = mid
            else:
                hi = mid - 1
        return lo + 1

    changes: list[dict] = []
    manual: list[dict] = []
    allowed: list[dict] = []
    edits: list[tuple[int, int, str]] = []
    claimed: dict[str, str] = {}

    for m in matches:
        start, end = m.span()
        chain = m.group(0)
        if chain.split(".")[0] not in roots:
            continue
        if chain in allow:
            allowed.append({"line": line_of(start), "chain": chain})
            continue

        # 段序列：单链各段 + 可跨行的续写段（仅当整链本身是已确证的包时才续，避免误吃普通成员链）
        segs = chain.split(".")
        bounds = []
        off = start
        for s in segs:
            bounds.append((off, off + len(s)))
            off += len(s) + 1
        cursor = end
        if chain in packages:
            for _ in range(6):
                nxt = NEXT_SEG.match(body, cursor)
                if not nxt or nxt.end() <= cursor:
                    break
                segs.append(nxt.group(1))
                bounds.append((nxt.start(1), nxt.end(1)))
                cursor = nxt.end()

        upper = next((k for k, s in enumerate(segs) if s[:1].isupper()), None)
        # 包前缀至少两段：单段（io.Foo.bar 之类）在这套命名里没有真 FQN，一律不当包，避免把变量链当 FQN
        if upper is not None and upper >= 2 and all(not s[:1].isupper() for s in segs[:upper]):
            pkg, sym_idx = ".".join(segs[:upper]), upper
        else:
            hit = next(
                ((k, ".".join(segs[:k])) for k in range(len(segs) - 1, 1, -1) if ".".join(segs[:k]) in packages),
                None,
            )
            if hit is None:
                why = "multi-line" if re.match(r"\s*\.\s*[A-Za-z_]", body[end:]) else "unresolved"
                manual.append({"line": line_of(start), "chain": chain, "why": why})
                continue
            sym_idx, pkg = hit

        symbol = segs[sym_idx]
        target = pkg + "." + symbol
        cls_start, cls_end = bounds[sym_idx]
        multiline = cls_start > bounds[0][1]
        shown = chain if not multiline else chain + " ⏎ " + ".".join(segs[len(chain.split(".")):])

        def record(used: str, need_import: bool) -> None:
            edits.append((start, cls_end, used))
            changes.append(
                {
                    "line": line_of(start),
                    "chain": shown,
                    "import": target,
                    "to": used,
                    "need_import": need_import,
                }
            )

        # ① 文件里已 import 过这个 FQN（含别名）：直接换成可用名，不补 import。
        #    别名就是为这类同名冲突准备的（规则 6），所以别名命中不当冲突。
        if target in fqn_to_name:
            record(fqn_to_name[target], False)
            continue
        # ② 默认导入面（java.lang.* / kotlin.*）：只缩名，绝不补 import。
        #    显式 import java.lang.String 会让本文件所有裸 String 变成 java.lang.String——
        #    它和 kotlin.String 在实参位不再互换，实测一片 Argument type mismatch。
        #    裸名本来就由默认导入指向同一类型，缩了才是等价改写。
        if pkg in DEFAULT_IMPORT_PACKAGES:
            conflict = None
            if symbol in imports and imports[symbol] != target:
                conflict = f"短名 {symbol} 已被 import {imports[symbol]} 占用"
            elif symbol in claimed and claimed[symbol] != target:
                conflict = f"同文件另有 {claimed[symbol]} 争用短名 {symbol}"
            elif symbol in file_decls:
                conflict = f"本文件已有同名顶层声明 {symbol}"
            elif symbol in same_pkg_decls:
                conflict = f"同包 {own_pkg} 已有同名声明 {symbol}"
            if conflict:
                manual.append({"line": line_of(start), "chain": shown, "why": conflict})
                continue
            claimed[symbol] = target
            record(symbol, False)
            continue
        # ③ 本包类型：无需 import
        if target == (own_pkg + "." + symbol):
            record(symbol, False)
            continue
        # ④ 需补 import —— 先过冲突判定
        conflict = None
        if symbol in imports and imports[symbol] != target:
            conflict = f"短名 {symbol} 已被 import {imports[symbol]} 占用（按仓规该走别名 import）"
        elif symbol in claimed and claimed[symbol] != target:
            conflict = f"同文件另有 {claimed[symbol]} 争用短名 {symbol}"
        elif symbol in file_decls:
            conflict = f"本文件已有同名顶层声明 {symbol}"
        elif symbol in same_pkg_decls:
            conflict = f"同包 {own_pkg} 已有同名声明 {symbol}"
        elif bare_uses(symbol) > 0 and pkg not in star_pkgs:
            conflict = f"文件内有 {bare_uses(symbol)} 处裸 {symbol} 来源不明（同包 / 星号导入），加 import 会改其解析"
        if conflict:
            manual.append({"line": line_of(start), "chain": shown, "why": conflict})
            continue
        claimed[symbol] = target
        record(symbol, True)

    if not changes:
        return None, changes, manual, allowed

    chars = list(text)
    for s, e, repl in sorted(edits, key=lambda t: t[0], reverse=True):
        chars[s:e] = list(repl)
    new_text = "".join(chars)

    need = sorted({c["import"] for c in changes if c["need_import"]})
    if need:
        new_text = insert_imports(new_text, need)
    return new_text, changes, manual, allowed


def import_sort_key(entry: str) -> tuple[int, str]:
    path = entry[len("import ") :].strip()
    if " as " in path:
        path = path.split(" as ")[0].strip()
    for gi, prefix in enumerate(IMPORTS_LAYOUT):
        if prefix != "*" and path.startswith(prefix):
            return gi, path
    return IMPORTS_LAYOUT.index("*"), path


def insert_imports(text: str, new_imports: list[str]) -> str:
    """按 layout 顺序逐条插到既有 import 块里（不整体重写，避免冲掉块内夹的行）。"""
    lines = text.split("\n")
    for fqn in new_imports:
        entry = f"import {fqn}"
        key = import_sort_key(entry)
        idxs = [i for i, l in enumerate(lines) if IMPORT_LINE.match(l.strip())]
        at = next((i for i in idxs if import_sort_key(lines[i].strip()) > key), None)
        if at is None:
            at = (idxs[-1] + 1) if idxs else ((next(i for i, l in enumerate(lines) if l.startswith("package ")) + 1) if any(
                l.startswith("package ") for l in lines) else 0)
            if not idxs and at < len(lines) and lines[at].strip() != "":
                lines.insert(at, "")
                at += 1
        lines.insert(at, entry)
    return "\n".join(lines)


# ---------------------------------------------------------------- 驱动
ALLOWLIST_REL = "config/fqn/allowlist.txt"


def load_allowlist(path: Path) -> dict[tuple[str, str], str]:
    """例外清单：``路径 :: 点号链 :: 理由`` 逐条三段（缺理由即解析失败）。"""
    entries: dict[tuple[str, str], str] = {}
    if not path.is_file():
        return entries
    try:
        raw_text = path.read_text(encoding="utf-8")
    except UnicodeDecodeError as ex:
        sys.exit(f"{path} 必须是 UTF-8（宿主 Add-Content / >> 会按 GBK 写坏中文）：{ex}")
    for lineno, raw in enumerate(raw_text.splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = [p.strip() for p in line.split("::")]
        if len(parts) != 3 or not all(parts):
            sys.exit(f"{path.relative_to(path.anchor)}:{lineno} 条目须为「路径 :: 点号链 :: 理由」三段：{raw}")
        entries[(parts[0], parts[1])] = parts[2]
    return entries


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--root", default=".")
    ap.add_argument("--apply", action="store_true", help="落盘改写（缺省只报告）")
    ap.add_argument("--check", action="store_true", help="门禁口径：清单外残留 / 例外失效即非零退出")
    ap.add_argument("--backup", default="", help="改写前把原文件按相对路径备份到该目录")
    ap.add_argument("--paths", nargs="*", default=[], help="仅处理路径含这些子串的文件")
    ap.add_argument("--report", default="", help="报告写入文件")
    ap.add_argument("--allowlist", default="", help=f"例外清单路径（缺省 <root>/{ALLOWLIST_REL}）")
    args = ap.parse_args()
    if args.apply and args.check:
        sys.exit("--check 与 --apply 互斥（门禁只读）")

    root = Path(args.root).resolve()
    allow_path = Path(args.allowlist) if args.allowlist else root / ALLOWLIST_REL
    allow = load_allowlist(allow_path)
    allow_used: set[tuple[str, str]] = set()
    all_files = collect_files(root)
    packages, decls, roots = build_index(all_files)
    targets = [f for f in all_files if not args.paths or any(p in f.as_posix() for p in args.paths)]

    report: list[str] = []
    n_touched = n_changes = n_manual = n_allowed = 0
    for f in targets:
        got = load(f)
        if got is None:
            continue
        text, newline = got
        bom = text.startswith("\ufeff")
        if bom:
            text = text[1:]
        if not CHAIN.search(masked_code(text)):
            continue
        rel = f.relative_to(root).as_posix()
        chains = frozenset(c for (p, c) in allow if p == rel)
        new_text, changes, manual, ok = analyze(text, packages, decls, roots, chains)
        for item in ok:
            allow_used.add((rel, item["chain"]))
        n_allowed += len(ok)
        kept_manual: list[dict] = []
        for mi in manual:
            key = (rel, mi["chain"])
            if key in allow:
                allow_used.add(key)
                n_allowed += 1
            else:
                kept_manual.append(mi)
        manual = kept_manual
        if not changes and not manual:
            continue
        report.append(f"=== {rel}  改写 {len(changes)} 处 / 待人工 {len(manual)} 处")
        for c in changes:
            tag = "+import" if c["need_import"] else ("别名" if c["to"] != c["import"].split(".")[-1] else "已导入")
            report.append(f"  L{c['line']} [{tag}] {c['chain']}  →  {c['to']}   ({c['import']})")
        for mi in manual:
            report.append(f"  L{mi['line']} [人工] {mi['chain']}  ⟵ {mi['why']}")
        n_changes += len(changes)
        n_manual += len(manual)
        if new_text and new_text != text:
            n_touched += 1
            if args.apply:
                if args.backup:
                    bak = Path(args.backup) / f.relative_to(root)
                    bak.parent.mkdir(parents=True, exist_ok=True)
                    bak.write_bytes(f.read_bytes())
                out = ("\ufeff" if bom else "") + new_text
                f.write_bytes(out.replace("\n", newline).encode("utf-8"))

    stale = sorted(set(allow) - allow_used)
    report.append(f"\n扫描 {len(targets)} 个 .kt / 改写 {n_changes} 处（{n_touched} 个文件）/ 待人工 {n_manual} 处 / 例外 {n_allowed} 处")
    if stale:
        report.append(f"例外清单失效条目 {len(stale)} 条（点号链已被改写或已不存在，条目须一并删除）：")
        for p, c in stale:
            report.append(f"  {p} :: {c} :: {allow[(p, c)]}")
    out = "\n".join(report) + "\n"
    report_path = Path(args.report) if args.report else root / "build" / "fqn-report.txt"
    report_path.parent.mkdir(parents=True, exist_ok=True)
    report_path.write_text(out, encoding="utf-8")
    print(f"报告 → {report_path}")
    print(
        f"{'改写' if args.apply else '待改写'} {n_changes} 处 / {n_touched} 文件 / 待人工 {n_manual} 处"
        f" / 例外 {n_allowed} 处 / 扫描 {len(targets)} 文件"
    )
    for line in report:
        if line.startswith("=== ") and not line.endswith("待人工 0 处"):
            print("  有待人工：" + line[4:])
    if not args.check:
        return 0
    if n_changes or n_manual or stale:
        print(
            f"\nKotlin 全限定名门禁红：{n_changes + n_manual} 处残留（架构规则 6：先 import 再用短名，"
            f"冲突用别名 import）+ {len(stale)} 条例外失效。"
        )
        print(f"修法：python tools/fix-kotlin-fqn.py --apply 后跑 ktlintFormat；"
              f"确要保留的写进 {ALLOWLIST_REL}（逐条给理由）。报告见上。")
        return 1
    print("Kotlin 全限定名门禁绿：代码位置零残留，例外清单全部有效。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
