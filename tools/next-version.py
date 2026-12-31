#!/usr/bin/env python3
"""生成 APK 版本：versionCode 沿用递增数字，versionName 用当天日期 + 序号。

用法：
    tools/next-version.py watch [--peek]
    tools/next-version.py phone [--peek]

不带 --peek 时会把新的 versionCode / versionName 写入 AndroidManifest.xml
（手表端）或 phone/build.gradle.kts（Summer Link），并把新的 versionName
打印到标准输出（用于 APK 文件名）。--peek 只计算不落盘，供 `--print-apk`
预览文件名。
"""

import argparse
import datetime
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
MANIFEST = ROOT / "AndroidManifest.xml"
PHONE_GRADLE = ROOT / "phone" / "build.gradle.kts"

# versionName 为日期 8 位 + 序号（至少 2 位），例如 2026123101。
DATE_NAME = re.compile(r"^(\d{8})(\d{2,})$")


def read_current(app):
    if app == "watch":
        text = MANIFEST.read_text(encoding="utf-8")
        code = int(re.search(r'android:versionCode="(\d+)"', text).group(1))
        name = re.search(r'android:versionName="([^"]*)"', text).group(1)
        return text, code, name
    if app == "phone":
        text = PHONE_GRADLE.read_text(encoding="utf-8")
        code = int(re.search(r"versionCode\s*=\s*(\d+)", text).group(1))
        name = re.search(r'versionName\s*=\s*"([^"]*)"', text).group(1)
        return text, code, name
    raise SystemExit(f"未知应用：{app}（可选 watch / phone）")


def next_code(current):
    """versionCode 保持原来的递增序列，从当前值加一。"""
    if current >= 100_000_000:
        raise SystemExit(
            f"当前 versionCode={current} 是日期编号，无法自动恢复递增序列；"
            "请先手动把它改回原来的版本号（例如手表端 115）。"
        )
    return current + 1


def next_name(current, today):
    """versionName 用当天日期 + 当天下一个序号；跨天或旧版本从 01 开始。"""
    match = DATE_NAME.match(current)
    if match and match.group(1) == today:
        sequence = int(match.group(2)) + 1
    else:
        sequence = 1
    candidate = int(f"{today}{sequence:02d}")
    if match and candidate <= int(current):
        raise SystemExit(
            f"生成的版本名 {candidate} 不大于当前 {current}，请检查系统日期："
            f"当前为 {today}。"
        )
    return str(candidate)


def write_watch(code, name):
    text, _, _ = read_current("watch")
    text = re.sub(
        r'android:versionCode="\d+"', f'android:versionCode="{code}"', text, count=1
    )
    text = re.sub(
        r'android:versionName="[^"]*"',
        f'android:versionName="{name}"',
        text,
        count=1,
    )
    MANIFEST.write_text(text, encoding="utf-8")


def write_phone(code, name):
    text, _, _ = read_current("phone")
    text = re.sub(
        r"versionCode\s*=\s*\d+", f"versionCode = {code}", text, count=1
    )
    text = re.sub(
        r'versionName\s*=\s*"[^"]*"',
        f'versionName = "{name}"',
        text,
        count=1,
    )
    PHONE_GRADLE.write_text(text, encoding="utf-8")


def main():
    parser = argparse.ArgumentParser(description="生成 APK 版本号")
    parser.add_argument("app", choices=["watch", "phone"])
    parser.add_argument("--peek", action="store_true", help="只计算，不写入文件")
    args = parser.parse_args()

    today = datetime.date.today().strftime("%Y%m%d")
    _, current_code, current_name = read_current(args.app)
    code = next_code(current_code)
    name = next_name(current_name, today)
    if not args.peek:
        if args.app == "watch":
            write_watch(code, name)
        else:
            write_phone(code, name)
    print(name)


if __name__ == "__main__":
    sys.exit(main())
