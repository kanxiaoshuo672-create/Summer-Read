#!/usr/bin/env python3
"""Summer Read 轻量样式/复杂度门禁。

不引入 ktlint/detekt 之类需要联网或额外二进制的依赖，只做可复现的文本级检查：
- 单文件行数、单函数行数、函数内最大嵌套深度、近似圈复杂度；
- 行尾空白与 Tab 缩进。

阈值是“基线 + 禁止恶化”：`tools/style-baseline.json` 记录目前已经超过阈值的
文件/函数及其数值；新增或变大才失败，修小后会自动通过，不需要改规则。
"""
from __future__ import annotations

import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BASELINE = ROOT / "tools" / "style-baseline.json"

FILE_LINES = 900
FUNCTION_LINES = 170
NESTING_DEPTH = 12
COMPLEXITY = 60
# 重复业务逻辑：忽略短小的样板函数，只比较足够长且确有控制流的函数体。
DUPLICATE_MIN_LINES = 20
DUPLICATE_MIN_COMPLEXITY = 8
# 卡片底层原语只能由 Ui 自身与 UiCard 调用，页面统一走 UiCard。
SURFACE_CALL = re.compile(r"\bUi\s*\.\s*drawSurface(?:Stroke|Morph|StrokeMorph)?\b")
# 页面不得把整屏范围同时作为 bandInset 的列表范围与当前行范围，否则卡片会被压窄。
BAND_INSET_FULL_RANGE = re.compile(
    r"bandInset\s*\(\s*[^,]+,\s*[^,]+,\s*([A-Za-z_]\w*)\s*,\s*([A-Za-z_]\w*)"
    r"\s*,\s*\1\s*,\s*\2\b",
    re.DOTALL,
)
SURFACE_ALLOWED = {
    "src/com/dsh/watchreader/Ui.kt",
    "src/com/dsh/watchreader/ui/UiCard.kt",
}
# flavor 专属源码不参与常规行数检查，但同样不得绕过 UiCard。
SURFACE_EXTRA_SOURCES = [
    ROOT / "src-fsc",
    ROOT / "src-standard",
]

SOURCES = [
    ROOT / "src",
    ROOT / "btcore" / "src" / "main",
    ROOT / "phone" / "src" / "main",
]

FUN = re.compile(
    r"^\s*(?:(?:public|internal|private|protected|override|suspend|inline|operator|open|final|"
    r"abstract|tailrec|external|actual|expect|data|static|synchronized)\s+)*fun\s+([A-Za-z_]\w*)\s*\(",
)
JAVA_FUN = re.compile(
    r"^\s{4,}(?:(?:public|private|protected|static|final|synchronized|abstract|native)\s+)+"
    r"[\w<>\[\], .?]+\s+([A-Za-z_]\w*)\s*\([^;]*\)\s*(?:throws [\w, .]+)?\{",
)


def strip_noise(text: str) -> str:
    """把注释和字符串替换成等长空白，保留换行，供大括号/深度扫描使用。"""
    out = list(text)
    i = 0
    n = len(text)
    state = "code"
    while i < n:
        c = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if state == "code":
            if c == "/" and nxt == "/":
                state = "line"
                out[i] = out[i + 1] = " "
                i += 2
                continue
            if c == "/" and nxt == "*":
                state = "block"
                out[i] = out[i + 1] = " "
                i += 2
                continue
            if c == '"':
                if text.startswith('"""', i):
                    state = "raw"
                    for k in range(3):
                        out[i + k] = " "
                    i += 3
                    continue
                state = "string"
                out[i] = " "
                i += 1
                continue
            if c == "'" and not text.startswith("'''", i):
                state = "char"
                out[i] = " "
                i += 1
                continue
            i += 1
            continue
        if state == "line":
            if c == "\n":
                state = "code"
            else:
                out[i] = " "
            i += 1
            continue
        if state == "block":
            if c == "*" and nxt == "/":
                out[i] = out[i + 1] = " "
                state = "code"
                i += 2
                continue
            if c != "\n":
                out[i] = " "
            i += 1
            continue
        if state in ("string", "char"):
            if c == "\\":
                out[i] = " "
                if i + 1 < n and text[i + 1] != "\n":
                    out[i + 1] = " "
                i += 2
                continue
            if (state == "string" and c == '"') or (state == "char" and c == "'"):
                out[i] = " "
                state = "code"
                i += 1
                continue
            if c != "\n":
                out[i] = " "
            i += 1
            continue
        # raw string
        if text.startswith('"""', i):
            for k in range(3):
                out[i + k] = " "
            state = "code"
            i += 3
            continue
        if c != "\n":
            out[i] = " "
        i += 1
    return "".join(out)


def function_blocks(path: Path) -> list[tuple[str, int, int, int, int]]:
    """返回 (name, startLine, endLine, lines, complexity)。"""
    text = path.read_text(encoding="utf-8", errors="ignore")
    clean = strip_noise(text)
    lines = text.splitlines()
    clean_lines = clean.splitlines()
    result = []
    for index, line in enumerate(clean_lines):
        m = FUN.match(line) or JAVA_FUN.match(line)
        if not m:
            continue
        # 只接受带块体的函数；表达式体（= ...）没有自己的缩进块。
        brace_line = index
        if "{" not in line:
            look = index + 1
            while look < len(clean_lines) and look <= index + 3 and not clean_lines[look].strip():
                look += 1
            if look >= len(clean_lines) or not clean_lines[look].lstrip().startswith("{"):
                continue
            brace_line = look
        open_at = clean.find("{", sum(len(x) + 1 for x in clean_lines[:brace_line]))
        if open_at < 0:
            continue
        depth = 0
        i = open_at
        max_depth = 0
        while i < len(clean):
            if clean[i] == "{":
                depth += 1
                max_depth = max(max_depth, depth)
            elif clean[i] == "}":
                depth -= 1
                if depth == 0:
                    break
            i += 1
        if depth != 0:
            continue
        start_line = index
        end_line = clean.count("\n", 0, i)
        body = clean[open_at + 1:i]
        complexity = len(re.findall(r"\b(?:if|when|catch|for|while)\b|&&|\|\||\?:", body))
        result.append((m.group(1), start_line + 1, end_line + 1, end_line - start_line + 1, max_depth, complexity))
    return result


def load_baseline() -> dict:
    if not BASELINE.exists():
        return {"files": {}, "functions": {}}
    return json.loads(BASELINE.read_text(encoding="utf-8"))


def main() -> int:
    baseline = load_baseline()
    base_files = baseline.get("files", {})
    base_funcs = baseline.get("functions", {})
    base_duplicates = set(baseline.get("duplicates", []))
    violations = []
    bodies: dict[str, list[str]] = {}

    files = sorted(
        p for source in SOURCES for p in source.rglob("*") if p.suffix in (".kt", ".java") and p.is_file()
    )
    for path in files:
        rel = path.relative_to(ROOT).as_posix()
        text = path.read_text(encoding="utf-8", errors="ignore")
        lines = text.splitlines()
        if len(lines) > FILE_LINES and len(lines) > base_files.get(rel, 0):
            violations.append(f"[file-lines] {rel}: {len(lines)} > {FILE_LINES}")
        for number, line in enumerate(lines, start=1):
            if line != line.rstrip():
                violations.append(f"[trailing-space] {rel}:{number}")
            if "\t" in line:
                violations.append(f"[tab-indent] {rel}:{number}")
        clean = strip_noise(text)
        if rel not in SURFACE_ALLOWED and SURFACE_CALL.search(clean):
            violations.append(f"[surface-call] {rel}: 请改用 UiCard，不得直接调用 Ui.drawSurface*")
        if BAND_INSET_FULL_RANGE.search(clean):
            violations.append(f"[band-inset] {rel}: 不得把整屏范围同时传为 bandInset 的列表范围和行范围")
        clean_lines = clean.splitlines()
        for name, start, end, length, depth, complexity in function_blocks(path):
            key = f"{rel}::{name}"
            if length >= DUPLICATE_MIN_LINES and complexity >= DUPLICATE_MIN_COMPLEXITY:
                normalized = "\n".join(line.strip() for line in clean_lines[start - 1:end] if line.strip())
                bodies.setdefault(normalized, []).append(key)
            allowed = base_funcs.get(key, {})
            if length > FUNCTION_LINES and length > allowed.get("lines", 0):
                violations.append(f"[function-lines] {rel}:{start} {name} {length} > {FUNCTION_LINES}")
            if depth > NESTING_DEPTH and depth > allowed.get("depth", 0):
                violations.append(f"[nesting] {rel}:{start} {name} depth {depth} > {NESTING_DEPTH}")
            if complexity > COMPLEXITY and complexity > allowed.get("complexity", 0):
                violations.append(f"[complexity] {rel}:{start} {name} {complexity} > {COMPLEXITY}")

    for source in SURFACE_EXTRA_SOURCES:
        for path in sorted(source.rglob("*.kt")):
            rel = path.relative_to(ROOT).as_posix()
            if rel in SURFACE_ALLOWED:
                continue
            clean = strip_noise(path.read_text(encoding="utf-8", errors="ignore"))
            if SURFACE_CALL.search(clean):
                violations.append(f"[surface-call] {rel}: 请改用 UiCard，不得直接调用 Ui.drawSurface*")
            if BAND_INSET_FULL_RANGE.search(clean):
                violations.append(f"[band-inset] {rel}: 不得把整屏范围同时传为 bandInset 的列表范围和行范围")

    for keys in bodies.values():
        if len(keys) < 2:
            continue
        new_keys = sorted(key for key in keys if key not in base_duplicates)
        if new_keys:
            violations.append(f"[duplicate-logic] 相同函数体: " + ", ".join(sorted(keys)))

    if violations:
        print("样式/复杂度检查失败：")
        for violation in violations:
            print("  " + violation)
        print("若为既有代码，请把当前数值写入 tools/style-baseline.json；新增代码不得靠基线绕过。")
        return 1
    print(f"样式/复杂度检查通过：{len(files)} 个文件（文件≤{FILE_LINES}行，函数≤{FUNCTION_LINES}行，"
          f"嵌套≤{NESTING_DEPTH}，复杂度≤{COMPLEXITY}）。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
