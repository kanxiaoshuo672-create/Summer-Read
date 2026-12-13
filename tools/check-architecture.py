#!/usr/bin/env python3
"""Summer Read 架构依赖检查。

只扫描源码，不依赖 Gradle 插件；任何违规都会打印文件、行号和依赖路径。
规则与 9.3.1 的实际包结构绑定，不机械照搬分层图。
"""
from __future__ import annotations

import re
import sys
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "src" / "com" / "dsh" / "watchreader"
BTCORE = ROOT / "btcore" / "src" / "main" / "java" / "com" / "dsh" / "srbt"

BACKUP_IMPLS = (
    "ReadingBackupManager",
    "LegacyBackupCoordinator",
    "BackupExportCoordinator",
    "BackupRestoreCoordinator",
    "BackupOperationGate",
    "BackupValidationService",
    "FullBackupTransaction",
    "RestoreJournalStore",
    "ReadingBackupRepository",
)
BOOK_IMPLS = (
    "BookFiles",
    "BookFileCoordinator",
    "BookImport",
    "BookFileAccess",
)


@dataclass
class Violation:
    rule: str
    path: Path
    line: int
    detail: str

    def render(self) -> str:
        rel = self.path.relative_to(ROOT)
        return f"[{self.rule}] {rel}:{self.line}: {self.detail}"


def read(path: Path) -> list[str]:
    return path.read_text(encoding="utf-8").splitlines()


def package_of(lines: list[str]) -> str:
    for line in lines:
        m = re.match(r"\s*package\s+([\w.]+)", line)
        if m:
            return m.group(1)
    return ""


def layer_of(path: Path) -> str:
    if path.is_relative_to(BTCORE):
        return "btcore"
    rel = path.relative_to(MAIN).as_posix()
    if rel.startswith("contracts/"):
        return "contracts"
    if rel.startswith("data/"):
        return "data"
    if rel.startswith("backup/"):
        return "backup"
    if rel.startswith("repository/"):
        return "repository"
    if rel.startswith("viewmodel/"):
        return "viewmodel"
    if rel.startswith("app/"):
        return "app"
    if rel.startswith("ui/") or rel.startswith("navigation/") or rel.startswith("import/"):
        return "ui"
    if rel.startswith("bt/"):
        return "ui"
    if rel.startswith(("reading/", "engine/", "epub/", "lifecycle/", "diagnostics/", "imports/", "files/")):
        return "support"
    if rel.endswith("View.kt") or rel in {
        "Screen.kt", "ScreenHost.kt", "MainActivity.kt", "Ui.kt", "Haptics.kt",
        "M3eControls.kt", "TransferControls.kt", "SettingsMaterialControls.kt",
        "LibraryRenderer.kt", "SettingsCardRenderer.kt", "CollectionNameDialog.kt",
        "BookSearchDialog.kt", "LibrarySearchDialog.kt", "SearchDialogControls.kt",
        "LibraryTouchController.kt", "SettingsTouchController.kt", "BackupView.kt",
        "Ui.kt", "Links.kt", "Prefs.kt", "Bookmarks.kt",
    }:
        return "ui"
    return "domain"


def check_file(path: Path, violations: list[Violation]) -> str:
    lines = read(path)
    layer = layer_of(path)
    for index, line in enumerate(lines, start=1):
        m = re.match(r"\s*import\s+(?:static\s+)?([\w.]+)", line)
        if not m:
            continue
        imp = m.group(1)
        target = imp.split(".")[-1]

        if layer == "contracts":
            if imp.startswith(("android.app.Activity", "android.view", "android.widget", "androidx.activity")):
                violations.append(Violation("Contracts→Android UI", path, index, imp))
            if imp.startswith("com.dsh.watchreader.") and not imp.startswith(
                ("com.dsh.watchreader.contracts", "com.dsh.watchreader.Book", "com.dsh.watchreader.Bookmark")
            ):
                violations.append(Violation("Contracts→上层", path, index, imp))

        if layer == "data":
            if imp.startswith(("com.dsh.watchreader.viewmodel", "com.dsh.watchreader.navigation",
                               "com.dsh.watchreader.backup", "com.dsh.watchreader.repository")) or target in (
                "MainActivity", "Screen", "ScreenHost",
            ) or imp.startswith("androidx.activity"):
                violations.append(Violation("Data→UI/ViewModel/Backup", path, index, imp))

        if layer == "backup":
            if imp.startswith(("com.dsh.watchreader.repository", "com.dsh.watchreader.viewmodel",
                               "com.dsh.watchreader.navigation")) or target in ("MainActivity", "Screen", "ScreenHost"):
                violations.append(Violation("Backup→Repository/UI", path, index, imp))
            if imp.startswith(("com.dsh.watchreader.data.", "com.dsh.watchreader.data")) and target in BOOK_IMPLS:
                violations.append(Violation("Backup→Data 书籍实现", path, index, imp))
            if imp == "com.dsh.watchreader.data" or imp == "com.dsh.watchreader.data.BookFiles":
                violations.append(Violation("Backup→Data 书籍实现", path, index, imp))

        if layer == "repository":
            if target in BACKUP_IMPLS:
                violations.append(Violation("Repository→Backup 实现", path, index, imp))
            if imp.startswith(("com.dsh.watchreader.viewmodel", "com.dsh.watchreader.navigation")) or target in (
                "MainActivity", "Screen", "ScreenHost",
            ):
                violations.append(Violation("Repository→UI/ViewModel", path, index, imp))

        if layer == "viewmodel":
            if imp.startswith(("android.app.Activity", "android.view", "android.widget", "androidx.activity")) or target in (
                "MainActivity", "Screen", "ScreenHost",
            ):
                violations.append(Violation("ViewModel→Android UI", path, index, imp))
            if target in BACKUP_IMPLS:
                violations.append(Violation("ViewModel→Backup 实现", path, index, imp))
            if imp.startswith("com.dsh.watchreader.navigation"):
                violations.append(Violation("ViewModel→Navigation", path, index, imp))

        if layer == "ui":
            if target in BACKUP_IMPLS:
                violations.append(Violation("UI→Backup 实现", path, index, imp))
            # 文件命名空间锁原语位于 files/（基础设施层），data/ 下的具体书籍实现仍禁止 UI 直接依赖。
            if imp.startswith("com.dsh.watchreader.data.") and target in ("BookFiles", "BookFileCoordinator", "BookImport"):
                violations.append(Violation("UI→Data 实现", path, index, imp))

        if path.is_relative_to(BTCORE):
            if imp.startswith(("com.dsh.watchreader", "androidx.activity", "android.widget")):
                violations.append(Violation("btcore→主应用 UI", path, index, imp))

    # Screen/View 不得直接持有 MainActivity 具体类型。
    if layer == "ui" and path.suffix in (".kt", ".java") and path.name not in {
        "MainActivity.kt", "AppNavigator.kt", "ImportIntentHandler.kt",
        "BtNotifications.kt", "TransferServerController.kt",
    }:
        text = "\n".join(lines)
        if re.search(r"\bMainActivity\b", text):
            for index, line in enumerate(lines, start=1):
                if re.search(r"\bMainActivity\b", line) and not line.strip().startswith(("//", "*", "/*")):
                    violations.append(Violation("UI→MainActivity 具体实现", path, index, line.strip()))

        if re.search(r"class\s+\w*View\s*\([^)]*MainActivity", text):
            violations.append(Violation("页面构造函数持有 MainActivity", path, 1, "class ...View(MainActivity)"))

    return layer


def main() -> int:
    files = sorted(
        list(MAIN.rglob("*.kt")) + list(MAIN.rglob("*.java")) +
        list(BTCORE.rglob("*.kt")) + list(BTCORE.rglob("*.java"))
    )
    violations: list[Violation] = []
    layers: dict[Path, str] = {}
    for path in files:
        layers[path] = check_file(path, violations)

    # 层间循环：只统计有实际 import 的层边。
    edges: set[tuple[str, str]] = set()
    for path in files:
        src_layer = layers[path]
        for line in read(path):
            m = re.match(r"\s*import\s+(?:static\s+)?([\w.]+)", line)
            if not m:
                continue
            imp = m.group(1)
            if not imp.startswith("com.dsh.watchreader."):
                continue
            rel = imp[len("com.dsh.watchreader."):]
            if rel.startswith("contracts"):
                dst = "contracts"
            elif rel.startswith("data"):
                dst = "data"
            elif rel.startswith("backup"):
                dst = "backup"
            elif rel.startswith("repository"):
                dst = "repository"
            elif rel.startswith("viewmodel"):
                dst = "viewmodel"
            elif rel.startswith("app"):
                dst = "app"
            else:
                continue
            if src_layer != dst:
                edges.add((src_layer, dst))

    cycle = find_cycle(edges)
    if cycle:
        violations.append(Violation("层间循环依赖", MAIN, 1, " -> ".join(cycle)))

    # 点名的监听器必须成对注册/释放。
    activity = MAIN / "MainActivity.kt"
    if activity.exists():
        text = activity.read_text()
        if "addListener(btShelfListener)" in text and "removeListener(btShelfListener)" not in text:
            violations.append(Violation("监听器未成对释放", activity, 1, "btShelfListener"))
        if "removeListener(btShelfListener)" in text and "addListener(btShelfListener)" not in text:
            violations.append(Violation("监听器只移除未注册", activity, 1, "btShelfListener"))
        if re.search(r"\bas\?+\s+ReadingBackupManager", text):
            violations.append(Violation("向下强转备份实现", activity, 1, "as? ReadingBackupManager"))

    contract = MAIN / "backup" / "ReadingBackupContracts.kt"
    if contract.exists() and "UnsupportedOperationException" in contract.read_text():
        violations.append(Violation("备份契约含默认不支持实现", contract, 1, "UnsupportedOperationException"))

    for path in files:
        for index, line in enumerate(read(path), start=1):
            if "GlobalScope" in line:
                violations.append(Violation("禁止 GlobalScope", path, index, line.strip()))

    if violations:
        print("架构检查失败：")
        for violation in violations:
            print("  " + violation.render())
        return 1
    print(f"架构检查通过：{len(files)} 个文件，{len(edges)} 条层间依赖，无违规。")
    return 0


def find_cycle(edges: set[tuple[str, str]]) -> list[str] | None:
    graph: dict[str, list[str]] = {}
    for a, b in edges:
        graph.setdefault(a, []).append(b)
    visiting: set[str] = set()
    visited: set[str] = set()
    stack: list[str] = []

    def visit(node: str) -> list[str] | None:
        if node in visiting:
            index = stack.index(node)
            return stack[index:] + [node]
        if node in visited:
            return None
        visiting.add(node)
        stack.append(node)
        for nxt in sorted(graph.get(node, [])):
            found = visit(nxt)
            if found:
                return found
        stack.pop()
        visiting.remove(node)
        visited.add(node)
        return None

    for node in sorted(graph):
        found = visit(node)
        if found:
            return found
    return None


if __name__ == "__main__":
    sys.exit(main())
