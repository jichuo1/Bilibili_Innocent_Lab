#!/usr/bin/env python3
"""Generate Telegram notes from the confirmed delivery, with AI-only Embedded summaries."""
from __future__ import annotations

import argparse
import logging
import re
import subprocess
from pathlib import Path

import generate_release_notes as release_notes
import llm_providers
from generate_canary_notes import SHA, TAG
from release_context import build_context, load_config
from release_note_common import (
    CATEGORY_ICONS,
    category_for_subject,
    is_build_maintenance,
    plugin_ecosystem_footer,
    translate_subject,
)
from telegram_delivery_state import previous_commit

MAX_NOTES_BYTES = 256 * 1024
EMBEDDED_TAG = re.compile(r"v\d+\.\d+\.\d+-embedded\.[1-9]\d*")


class EmbeddedNotesError(ValueError):
    """Embedded AI note failure carrying diagnostics so CI can still publish the report without writing notes."""

    def __init__(self, message: str, result: release_notes.GenerationResult) -> None:
        super().__init__(message)
        self.result = result


def _embedded_failure(message: str, result: release_notes.GenerationResult) -> EmbeddedNotesError:
    result.source = "失败"
    result.warnings.append(message)
    result.changelog = "（未生成公告：本次拒绝发布，不回退提交档案。）\n"
    return EmbeddedNotesError(message, result)


def validate_identity(repo: Path, tag: str, commit: str, before: str) -> None:
    if (not (TAG.fullmatch(tag) or EMBEDDED_TAG.fullmatch(tag))
            or not SHA.fullmatch(commit) or (before and not SHA.fullmatch(before))):
        raise ValueError("Invalid Telegram changelog identity")
    for revision in [commit] + ([before] if before else []):
        subprocess.run(["git", "cat-file", "-e", revision + "^{commit}"], cwd=repo, check=True, capture_output=True)


def _collect_commits(repo: Path, before: str, commit: str) -> list[tuple[str, str]]:
    revision = f"{before}..{commit}" if before else commit
    subjects = subprocess.check_output(
        ["git", "log", "--reverse", "--topo-order", "--format=%h%x1f%s", revision],
        cwd=repo, text=True, encoding="utf-8", timeout=60,
    ).splitlines()
    # 不限提交数、不按标题去重、不过滤维护或 merge：每项保留提交短 SHA。
    return [tuple(row.split("\x1f", 1)) for row in subjects]  # type: ignore[misc]


def _canary_header(tag: str, commit: str, before: str, total: int) -> str:
    if before:
        range_line = f"基线：{before} → {commit} · 共 {total} 个提交"
    else:
        range_line = f"首次发布（含所选源码完整提交历史） · 源码：{commit} · 共 {total} 个提交"
    return f"🧪 Bilibili Innocent Lab {tag}\nCanary 开发版 · 更新公告\n\n{range_line}"


def _render_rule_sections(entries: list[tuple[str, str]]) -> list[str]:
    grouped: dict[str, list[str]] = {category: [] for category in release_notes.CATEGORY_KEYS.values()}
    seen_subjects: set[str] = set()
    seen_rendered: set[str] = set()
    for _, subject in entries:
        if not subject or subject in seen_subjects:
            continue
        seen_subjects.add(subject)
        if is_build_maintenance(subject):
            continue
        translated = translate_subject(subject) or subject
        if translated in seen_rendered:
            continue
        seen_rendered.add(translated)
        category = category_for_subject(subject)
        if category in grouped:
            grouped[category].append(translated)
    sections: list[str] = []
    for category in release_notes.CATEGORY_KEYS.values():
        items = grouped[category]
        if not items:
            continue
        sections.append("\n".join([f"{CATEGORY_ICONS[category]} {category}", *(f"• {item}" for item in items)]))
    if not sections:
        sections.append("本次以构建与维护调整为主，功能与界面没有可感知的变化。")
    return sections


def _render_ai_sections(notes: release_notes.ReleaseNotes) -> list[str]:
    sections: list[str] = []
    summary = "".join(notes.summary).strip()
    if summary:
        sections.append(summary)
    for category, title in release_notes.CATEGORY_KEYS.items():
        entries = [item for item in notes.items if item.category == category]
        if not entries:
            continue
        block = [f"{CATEGORY_ICONS[title]} {title}"]
        groups: dict[str, list[release_notes.NoteItem]] = {}
        for item in entries:
            groups.setdefault(item.group, []).append(item)
        first_group = True
        for group, grouped in sorted(groups.items(), key=lambda pair: pair[0] != ""):
            if not first_group:
                block.append("")
            first_group = False
            if group:
                block.append(group)
            block.extend(f"• {item.text}" for item in grouped)
        sections.append("\n".join(block))
    if not notes.items:
        sections.append("本次以构建与维护调整为主，功能与界面没有可感知的变化。")
    return sections


def _render_canary_announcement(tag: str, commit: str, before: str, entries: list[tuple[str, str]], *,
                                ai_notes: release_notes.ReleaseNotes | None = None,
                                repository_url: str = "") -> str:
    sections = [_canary_header(tag, commit, before, len(entries))]
    if ai_notes is not None:
        sections.extend(_render_ai_sections(ai_notes))
    elif entries:
        sections.extend(_render_rule_sections(entries))
    else:
        sections.append("本次没有新增提交，仅重新发布所选构建。")
    if entries:
        archive_lines = [f"📜 完整提交记录（{len(entries)}）"]
        for short_sha, subject in entries:
            archive_lines.append(f"- {translate_subject(subject) or subject} ({short_sha})")
        sections.append("\n".join(archive_lines))
    repo_url = repository_url.strip().rstrip("/")
    if repo_url and before and before != commit and entries:
        sections.append(f"完整代码差异：{repo_url}/compare/{before}...{commit}")
    sections.append(f"🧩 {plugin_ecosystem_footer(markdown=False)}")
    return "\n\n".join(sections) + "\n"


def generate(repo: Path, tag: str, commit: str, before: str = "", *, repository_url: str = "") -> str:
    validate_identity(repo, tag, commit, before)
    entries = _collect_commits(repo, before, commit)
    notes = _render_canary_announcement(tag, commit, before, entries, repository_url=repository_url)
    if len(notes.encode("utf-8")) > MAX_NOTES_BYTES:
        raise ValueError("Complete Telegram announcement exceeds the delivery budget; no entries were truncated")
    return notes


def generate_announcement(repo: Path, tag: str, commit: str, before: str = "", *,
                          use_llm: bool = True, config: dict | None = None,
                          slots: list[llm_providers.ProviderSlot] | None = None,
                          repository_url: str = "") -> release_notes.GenerationResult:
    embedded = EMBEDDED_TAG.fullmatch(tag) is not None
    entries: list[tuple[str, str]] = []
    if embedded:
        validate_identity(repo, tag, commit, before)
        # 回滚的范围也可能为空，必须先验证后继关系，不能将回滚说成没有变化。
        if before and subprocess.run(["git", "merge-base", "--is-ancestor", before, commit],
                                     cwd=repo, capture_output=True, timeout=60).returncode != 0:
            raise ValueError("Embedded 所选构建不是上次确认交付的后继，拒绝生成可能误导的 AI 总结。")
        # 完整范围只作为 AI 证据，不生成提交档案，也不对历史文本应用交付预算。
        complete = f"{tag}\n\n本次源码：{commit}。\n\n"
    else:
        validate_identity(repo, tag, commit, before)
        entries = _collect_commits(repo, before, commit)
        complete = _render_canary_announcement(tag, commit, before, entries, repository_url=repository_url)
        if len(complete.encode("utf-8")) > MAX_NOTES_BYTES:
            raise ValueError("Complete Telegram announcement exceeds the delivery budget; no entries were truncated")
    revision = f"{before}..{commit}" if before else commit
    count = int(subprocess.check_output(["git", "rev-list", "--count", "--no-merges", revision],
                                       cwd=repo, text=True, timeout=60))
    result = release_notes.GenerationResult(complete, "", "规则版", previous_tag=before or None, commit_count=count)
    if embedded:
        if not use_llm:
            result.changelog += "仅验证，未调用AI；本次不生成更新总结。\n"
            result.source = "仅验证"
            return result
        if before == commit:
            result.changelog += "本次没有新增提交，仅重新发布所选构建。\n"
            result.source = "无新增提交"
            return result
        if not count:
            raise ValueError("Embedded 新增范围仅含合并提交，无法通过 AI 完整覆盖校验。")
    elif not use_llm or not count:
        result.log.append("未启用 AI 或没有新增的非合并提交，保留完整提交记录。")
        return result
    if not embedded and before and subprocess.run(["git", "merge-base", "--is-ancestor", before, commit],
                                                 cwd=repo, capture_output=True, timeout=60).returncode != 0:
        result.warnings.append("所选构建不是上次交付的后继，保留精确提交范围，不生成可能误导的 AI 净变化总结。")
        return result
    if slots is None:
        slots, problems = llm_providers.load_slots()
        result.warnings.extend(problems)
    if not slots:
        if embedded:
            raise _embedded_failure("Embedded AI 总结未配置可用模型，请检查 RELEASE_NOTES_LLM_<N>_API_KEY 及槽位配置。", result)
        result.warnings.append("未配置任何 RELEASE_NOTES_LLM_<N>_API_KEY，使用完整提交记录。")
        return result
    config = config if config is not None else load_config(release_notes.TEMPLATES_DIR)
    # Embedded 复用现有 Telegram/Canary 模型契约与预算；通道差异仅在公告和报告渲染。
    context = build_context(repo, config, channel="canary", release_tag=tag, commit=commit,
                            fetch_published=False, baseline_commit=before)
    outcome = release_notes.generate_with_llm(context, config, slots, result.log, result.warnings)
    if outcome is None:
        if embedded:
            raise _embedded_failure("Embedded AI 总结生成失败或未通过完整覆盖校验，拒绝发布，不回退提交档案。", result)
        result.warnings.append("AI 总结未通过完整覆盖校验，已回退整个范围的完整提交记录。")
        return result
    notes, source = outcome
    if embedded:
        lines = list(notes.summary)
        for category, title in release_notes.CATEGORY_KEYS.items():
            items = [item for item in notes.items if item.category == category]
            if items:
                lines.extend(["", title])
                lines.extend("- " + (item.group + "：" if item.group else "") + item.text for item in items)
        if not notes.items:
            lines.append("本次以构建与维护调整为主，功能与界面没有可感知的变化。")
        announcement = complete + "本次更新\n" + "\n".join(lines).strip() + "\n"
    else:
        announcement = _render_canary_announcement(tag, commit, before, entries,
                                                   ai_notes=notes, repository_url=repository_url)
    if len(announcement.encode("utf-8")) > MAX_NOTES_BYTES:
        if embedded:
            raise _embedded_failure("Embedded AI 摘要超出公告预算，拒绝发布，不回退提交档案。", result)
        result.warnings.append("AI 摘要追加后超出公告预算，保留完整提交记录，不截断任何提交。")
        return result
    result.changelog = announcement
    result.summary = "".join(notes.summary)
    result.source = source
    return result


def resolve_baseline(tag: str, confirmed: str, manual: str = "") -> str:
    """A manual baseline only seeds the first Embedded delivery; a confirmed delivery always wins."""
    if not manual:
        return confirmed
    if not EMBEDDED_TAG.fullmatch(tag):
        raise ValueError("手动基线只用于 Embedded 发布。")
    if not SHA.fullmatch(manual):
        raise ValueError("手动基线必须是完整的 40 位提交 SHA。")
    if confirmed and confirmed.lower() != manual.lower():
        raise ValueError("频道已有确认的 Embedded 投递，不能用手动基线覆盖。")
    return manual.lower()


def _write_report(result: release_notes.GenerationResult, report_channel: str, tag: str,
                  report_output: Path | None, summary: Path | None) -> None:
    report = release_notes.render_report(result, report_channel, tag)
    if report_output:
        report_output.parent.mkdir(parents=True, exist_ok=True)
        report_output.write_text(report, encoding="utf-8", newline="\n")
    if summary:
        with summary.open("a", encoding="utf-8", newline="\n") as output:
            output.write(report)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo-root", required=True, type=Path)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--channel", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--no-llm", action="store_true", help="Validate a dry-run without calling any model")
    parser.add_argument("--report-output", type=Path)
    parser.add_argument("--summary", type=Path)
    parser.add_argument("--baseline-commit", default="",
                        help="Manual Embedded dispatch only: source of the last post when no delivery is confirmed")
    parser.add_argument("--repository-url", default="",
                        help="Optional repository URL used to render the Canary compare link")
    args = parser.parse_args()
    logging.basicConfig(level=logging.INFO, format="[release-notes] %(message)s")
    before = resolve_baseline(args.tag, previous_commit(args.channel), args.baseline_commit.strip())
    report_channel = "embedded" if EMBEDDED_TAG.fullmatch(args.tag) else "canary"
    try:
        result = generate_announcement(args.repo_root, args.tag, args.commit, before,
                                       use_llm=not args.no_llm, repository_url=args.repository_url)
    except EmbeddedNotesError as error:
        _write_report(error.result, report_channel, args.tag, args.report_output, args.summary)
        raise
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(result.changelog, encoding="utf-8", newline="\n")
    _write_report(result, report_channel, args.tag, args.report_output, args.summary)
    label = "Embedded AI summary" if report_channel == "embedded" else "complete Telegram announcement"
    print(f"Prepared {label} from {before or 'the first commit'} to {args.commit}; source: {result.source}")


if __name__ == "__main__":
    main()
