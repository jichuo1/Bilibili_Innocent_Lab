#!/usr/bin/env python3
"""Generate standardized Release notes for jichuo1/Bilibili_Innocent_Lab_Plugins.

复用 BIL 主仓库的更新公告策略与公共组件：
- `llm_providers`：三槽位提供商调度、格式降级、密钥脱敏与安全护栏；
- `generate_release_notes`：同一套文风提示词、分批/归并、JSON 结构/长度/禁词/覆盖校验与本地 Markdown 渲染；
- `release_context` / `release_note_common` / `generate_stable_changelog`：路径作用域净 diff、提交映射与规则兜底。
"""

from __future__ import annotations

import argparse
import json
import logging
import os
import re
import subprocess
import sys
import urllib.error
import urllib.request
from dataclasses import dataclass
from pathlib import Path

import generate_release_notes as base_notes
import generate_stable_changelog
import llm_providers
import release_context
import release_notes_receipt
from release_note_common import escape_markdown_text

TEMPLATES_DIR = Path(__file__).resolve().parent
PLUGIN_CONFIG_NAME = "plugin_release_notes_config.json"
PLUGIN_TEMPLATE_NAME = "plugin-release.md"
PLUGIN_OVERRIDE_SUBDIR = ("release-notes", "plugins")
PROVENANCE_COMMIT_RE = re.compile(r"<!--\s*bilab-plugin-source-commit:\s*([0-9a-fA-F]{40})\s*-->")
COMMIT_REF_RE = re.compile(r"^[0-9a-fA-F]{7,40}$")
VERSION_TAG_RE = re.compile(r"^v([0-9]+)\.([0-9]+)\.([0-9]+)(?:-([0-9A-Za-z.-]+))?$")

COMMON_PLUGIN_PATHSPECS: tuple[str, ...] = (
    "Bilibili_Innocent_Lab/plugin-api",
    "Bilibili_Innocent_Lab/build-logic/src/main/java/com/bilibili/innocentlab/buildlogic/BilBilpPureDexSupport.java",
    "Bilibili_Innocent_Lab/build-logic/src/main/java/com/bilibili/innocentlab/buildlogic/BilDexClassDefCheck.java",
    "Bilibili_Innocent_Lab/build-logic/src/main/java/com/bilibili/innocentlab/buildlogic/BilMediaElf16KbCheck.java",
)

PLUGIN_MODULE_PATHSPECS: dict[str, tuple[str, ...]] = {
    "audio-ort": ("Bilibili_Innocent_Lab/plugins/audio-ort",),
    "frame-rife": ("Bilibili_Innocent_Lab/plugins/frame-rife",),
    "comment-classifier": ("Bilibili_Innocent_Lab/plugins/comment-classifier",),
    "comment-visibility": ("Bilibili_Innocent_Lab/plugins/comment-visibility",),
    "sponsorblock": ("Bilibili_Innocent_Lab/plugins/sponsorblock",),
    "visual-sr-cls": ("Bilibili_Innocent_Lab/plugins/visual-sr-cls",),
    "all": (
        "Bilibili_Innocent_Lab/plugins/audio-ort",
        "Bilibili_Innocent_Lab/plugins/frame-rife",
        "Bilibili_Innocent_Lab/plugins/comment-classifier",
        "Bilibili_Innocent_Lab/plugins/comment-visibility",
        "Bilibili_Innocent_Lab/plugins/sponsorblock",
        "Bilibili_Innocent_Lab/plugins/visual-sr-cls",
    ),
}

LOGGER = logging.getLogger(__name__)


@dataclass(frozen=True)
class PluginBaseline:
    commit: str | None
    release_tag: str | None = None
    release_body: str = ""


def load_plugin_config(templates_dir: Path = TEMPLATES_DIR) -> dict:
    return json.loads((templates_dir / PLUGIN_CONFIG_NAME).read_text(encoding="utf-8"))


def plugin_pathspecs(plugin_selection: str) -> tuple[str, ...]:
    key = plugin_selection.strip().lower()
    if key not in PLUGIN_MODULE_PATHSPECS:
        raise ValueError(f"Unsupported plugin selection: {plugin_selection}")
    return (*PLUGIN_MODULE_PATHSPECS[key], *COMMON_PLUGIN_PATHSPECS)


def _semver_sort_key(tag: str) -> tuple[int, int, int, int, str] | None:
    match = VERSION_TAG_RE.fullmatch(tag.strip())
    if match is None:
        return None
    major, minor, patch = int(match.group(1)), int(match.group(2)), int(match.group(3))
    prerelease = match.group(4) or ""
    return (major, minor, patch, 1 if not prerelease else 0, prerelease)


def _git_verify_commit(repo_root: Path, ref: str) -> str | None:
    result = subprocess.run(
        ["git", "rev-parse", "--verify", "--quiet", f"{ref}^{{commit}}"],
        cwd=repo_root,
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
        text=True,
        encoding="utf-8",
    )
    if result.returncode != 0:
        return None
    return result.stdout.strip().lower()


def _is_ancestor(repo_root: Path, older: str, newer: str) -> bool:
    return subprocess.run(
        ["git", "merge-base", "--is-ancestor", older, newer],
        cwd=repo_root,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    ).returncode == 0


def fetch_plugin_releases(plugin_repo: str) -> list[dict]:
    if not plugin_repo or not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", plugin_repo):
        return []
    api = os.environ.get("GITHUB_API_URL", "https://api.github.com").rstrip("/")
    headers = {
        "Accept": "application/vnd.github+json",
        "User-Agent": "bilibili-innocent-lab-plugin-release-notes",
    }
    token = os.environ.get("PLUGIN_REPO_TOKEN") or os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    request = urllib.request.Request(
        f"{api}/repos/{plugin_repo}/releases?per_page=30",
        headers=headers,
    )
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            payload = json.loads(response.read().decode("utf-8"))
            return payload if isinstance(payload, list) else []
    except (urllib.error.URLError, TimeoutError, ValueError):
        return []


def resolve_plugin_baseline(
    repo_root: Path,
    commit: str,
    plugin_repo: str,
    release_tag: str,
    explicit_baseline: str = "",
    *,
    releases: list[dict] | None = None,
    fetch_releases: bool = True,
) -> PluginBaseline:
    target_sha = _git_verify_commit(repo_root, commit) or commit
    manual = explicit_baseline.strip()
    if manual:
        if not COMMIT_REF_RE.fullmatch(manual):
            raise ValueError(f"Invalid baseline commit SHA: {explicit_baseline}")
        resolved = _git_verify_commit(repo_root, manual)
        if resolved is None:
            raise ValueError(f"Baseline commit does not exist locally: {explicit_baseline}")
        if not _is_ancestor(repo_root, resolved, target_sha):
            raise ValueError(f"Baseline commit {resolved[:7]} is not an ancestor of {target_sha[:7]}")
        return PluginBaseline(commit=resolved)

    if releases is None and fetch_releases:
        releases = fetch_plugin_releases(plugin_repo)
    if not releases:
        return PluginBaseline(commit=None)

    current_key = _semver_sort_key(release_tag)
    candidates: list[tuple[tuple[int, int, int, int, str], dict]] = []
    for rel in releases:
        if not isinstance(rel, dict) or rel.get("draft"):
            continue
        tag = str(rel.get("tag_name") or "").strip()
        if not tag or tag == release_tag:
            continue
        parsed = _semver_sort_key(tag)
        if parsed is None:
            continue
        if current_key is not None and parsed >= current_key:
            continue
        candidates.append((parsed, rel))

    if not candidates:
        return PluginBaseline(commit=None)

    _, prev_rel = max(candidates, key=lambda pair: pair[0])
    prev_tag = str(prev_rel.get("tag_name") or "").strip() or None
    prev_body = str(prev_rel.get("body") or "")
    marker = PROVENANCE_COMMIT_RE.search(prev_body)
    if marker is None:
        return PluginBaseline(commit=None, release_tag=prev_tag, release_body=prev_body)
    resolved = _git_verify_commit(repo_root, marker.group(1))
    if resolved is None or not _is_ancestor(repo_root, resolved, target_sha):
        return PluginBaseline(commit=None, release_tag=prev_tag, release_body=prev_body)
    return PluginBaseline(commit=resolved, release_tag=prev_tag, release_body=prev_body)


def list_pathscoped_commits(
    repo_root: Path,
    revision_range: str,
    pathspecs: tuple[str, ...],
) -> list[release_context.CommitInfo]:
    args = [
        "log",
        "--reverse",
        "--no-merges",
        "--date=short",
        "--format=%x1e%H%x1f%ad%x1f%s%x1f%b%x1f",
        "--numstat",
        revision_range,
        "--",
        *pathspecs,
    ]
    raw = release_context.run_git(repo_root, *args)
    commits: list[release_context.CommitInfo] = []
    for record in raw.split("\x1e"):
        if not record.strip():
            continue
        parts = record.split("\x1f")
        if len(parts) < 5:
            continue
        sha, date, subject, body, numstat = parts[:5]
        churn: list[tuple[int, str]] = []
        insertions = deletions = 0
        for line in numstat.strip().splitlines():
            columns = line.split("\t")
            if len(columns) != 3:
                continue
            added, removed, path = columns
            added_count = int(added) if added.isdigit() else 0
            removed_count = int(removed) if removed.isdigit() else 0
            insertions += added_count
            deletions += removed_count
            churn.append((added_count + removed_count, path))
        churn.sort(reverse=True)
        commits.append(
            release_context.CommitInfo(
                sha=sha.strip(),
                date=date.strip(),
                subject=subject.strip(),
                body=body.strip(),
                files_changed=len(churn),
                insertions=insertions,
                deletions=deletions,
                top_files=tuple(path for _, path in churn[:5]),
            )
        )
    return commits


def _format_catalog_evidence(catalog_data: dict) -> str:
    plugins = catalog_data.get("plugins") or []
    if not plugins:
        return ""
    lines = []
    for entry in plugins:
        pid = entry.get("pluginId", "")
        name = entry.get("displayNameZh") or entry.get("displayName") or pid
        ver_name = entry.get("versionName", "")
        ver_code = entry.get("versionCode", "")
        abis = ", ".join(entry.get("supportedAbis") or []) or "通用"
        size_mb = float(entry.get("sizeBytes") or 0) / (1024.0 * 1024.0)
        summary = entry.get("summaryZh") or entry.get("summary") or ""
        lines.append(
            f"- {name}（{pid}）v{ver_name}（versionCode={ver_code}，架构 {abis}，{size_mb:.2f} MiB）：{summary}"
        )
    return "\n".join(lines)


def build_plugin_context(
    repo_root: Path,
    config: dict,
    *,
    plugin_selection: str,
    release_tag: str,
    commit: str,
    catalog_data: dict,
    baseline: PluginBaseline,
) -> release_context.ReleaseContext:
    pathspecs = plugin_pathspecs(plugin_selection)
    target_sha = _git_verify_commit(repo_root, commit) or commit
    revision_range = f"{baseline.commit}..{target_sha}" if baseline.commit else target_sha
    commits = list_pathscoped_commits(repo_root, revision_range, pathspecs)
    context = release_context.ReleaseContext(
        channel="stable",
        release_tag=release_tag,
        previous_tag=baseline.commit,
        commit=target_sha,
        commits=commits,
    )
    context.repo_root = repo_root
    context.user_text_paths = ()
    context.evidence_paths = pathspecs

    budget = int(config.get("max_context_chars", 60000))
    strip_prefixes = config.get("path_strip_prefixes", [])

    def add(title: str, body: str, share: int) -> None:
        nonlocal budget
        if not body.strip() or budget <= 0:
            return
        clipped, truncated = release_context._clip(body, min(share, budget))
        context.truncated |= truncated
        context.sections.append((title, clipped))
        budget -= len(clipped)

    index_budget = min(20000, budget)
    per_commit = index_budget // max(1, len(commits)) - 1
    index_lines = []
    for info in commits:
        prefix = f"- {info.sha[:7]} "
        subject = info.subject
        if len(prefix) + len(subject) > per_commit:
            subject = subject[:max(0, per_commit - len(prefix) - 1)] + "…"
            context.truncated = True
        index_lines.append(prefix + subject)
    context.commit_index_complete = len("\n".join(index_lines)) <= index_budget
    add("完整提交索引（时间正序；每个 SHA 必须归类）", "\n".join(index_lines) or "（无提交）", index_budget)

    add("本次发布的官方插件包清单", _format_catalog_evidence(catalog_data), 6000)

    commit_lines = []
    for info in commits:
        line = (
            f"- {info.sha[:7]} {info.date} {info.subject} "
            f"（{info.files_changed} 个文件，+{info.insertions}/-{info.deletions}）"
        )
        if info.body:
            line += "\n  正文：" + info.body.replace("\n", " ")[:400]
        if info.top_files:
            line += "\n  主要文件：" + ", ".join(path.rsplit("/", 1)[-1] for path in info.top_files)
        commit_lines.append(line)
    add("提交记录详情（只代表开发过程，可截断）", "\n".join(commit_lines) or "（无提交）", 6000)

    diff_base = baseline.commit or release_context.EMPTY_TREE_SHA
    ignored = config.get("ignored_path_patterns", [])
    numstat = release_context.run_git(repo_root, "diff", "--numstat", diff_base, target_sha, "--", *pathspecs)
    churn: list[tuple[int, str]] = []
    for line in numstat.splitlines():
        columns = line.split("\t")
        if len(columns) == 3 and not release_context._matches(columns[2], ignored):
            added, removed, path = columns
            total = (int(added) if added.isdigit() else 0) + (int(removed) if removed.isdigit() else 0)
            churn.append((total, path))
    churn.sort(reverse=True)
    add(
        "净文件变化（按改动量排序）",
        "\n".join(f"- {release_context.short_path(path, strip_prefixes)} ({total})" for total, path in churn[:80]),
        6000,
    )

    if baseline.release_tag and baseline.release_body.strip():
        stripped = release_context.strip_release_template(baseline.release_body)
        if stripped:
            add(
                f"上一发布 {baseline.release_tag} 的正文（仅作语气与粒度参考，不要复述其内容）",
                stripped,
                5000,
            )

    source_prefixes = tuple(config.get("source_prefixes", []))
    excerpts = []
    for _, path in churn:
        if budget - sum(len(part) for part in excerpts) < 2000:
            break
        if source_prefixes and not path.startswith(source_prefixes):
            continue
        patch = release_context.run_git(repo_root, "diff", "-U1", diff_base, target_sha, "--", path)
        excerpt, _ = release_context._clip(
            release_context.changed_lines_only(patch).replace(
                path, release_context.short_path(path, strip_prefixes)
            ),
            3000,
        )
        if excerpt:
            excerpts.append(excerpt)
    add("源码净变化摘录（按改动量排序，已截断）", "\n\n".join(excerpts), budget)
    return context


def fallback_plugin_changelog(
    context: release_context.ReleaseContext,
    main_repository_url: str,
) -> str:
    repo_url = main_repository_url.rstrip("/")
    commits = context.commits
    if not commits:
        lines = ["- 与上一插件发布对应源码一致，本次更新分发包构建、签名或目录清单。"]
        if context.previous_tag:
            lines.extend([
                "",
                f"> [查看从 `{context.previous_tag[:7]}` 到本次提交的完整差异]"
                f"({repo_url}/compare/{context.previous_tag}...{context.commit})",
            ])
        return "\n".join(lines).rstrip() + "\n"

    entries = [(info.sha, info.subject) for info in commits]
    categorized = generate_stable_changelog.render_categorized_entries(entries, repo_url)
    complete = ["", "<details>", f"<summary>📜 完整提交记录（{len(commits)}）</summary>", ""]
    complete.extend(
        f"- {escape_markdown_text(info.subject)} ([`{info.sha[:7]}`]({repo_url}/commit/{info.sha}))"
        for info in commits
    )
    complete.extend(["", "</details>"])
    body = categorized + "\n" + "\n".join(complete)
    if context.previous_tag:
        body += (
            f"\n\n> [查看从 `{context.previous_tag[:7]}` 到本次提交的完整差异]"
            f"({repo_url}/compare/{context.previous_tag}...{context.commit})"
        )
    return body.rstrip() + "\n"


def fallback_plugin_summary(catalog_data: dict, changelog: str, release_tag: str) -> str:
    plugins = catalog_data.get("plugins") or []
    names = [
        str(entry.get("displayNameZh") or entry.get("displayName") or entry.get("pluginId") or "").strip()
        for entry in plugins
    ]
    names = [name for name in names if name]
    target_text = "、".join(names) if names else f"官方插件 {release_tag}"
    stats = base_notes.fallback_summary(changelog)
    first = base_notes.space_cjk_latin(f"本次面向官方插件仓库发布 {target_text}。")
    return f"{first}{stats}"


def render_plugin_assets_table(catalog_data: dict, plugin_repo: str) -> str:
    plugins = catalog_data.get("plugins") or []
    if not plugins:
        return "| 插件包 | 说明 | 支持架构 | 体积 / SHA-256 |\n| --- | --- | :---: | --- |\n| — | 本次无插件资产条目 | — | — |"
    rows = [
        "| 插件包 | 说明 | 支持架构 | 体积 / SHA-256 |",
        "| --- | --- | :---: | --- |",
    ]
    repo = plugin_repo.strip()
    for entry in plugins:
        file_name = str(entry.get("fileName") or "").strip()
        release_tag = str(entry.get("releaseTag") or "").strip()
        urls = entry.get("downloadUrls") or []
        download_url = str(urls[0]).strip() if urls else f"https://github.com/{repo}/releases/download/{release_tag}/{file_name}"
        display_name = str(entry.get("displayNameZh") or entry.get("displayName") or entry.get("pluginId") or file_name)
        plugin_id = str(entry.get("pluginId") or "").strip()
        abis = " / ".join(f"`{abi}`" for abi in (entry.get("supportedAbis") or [])) or "—"
        size_bytes = int(entry.get("sizeBytes") or 0)
        size_mib = size_bytes / (1024.0 * 1024.0)
        sha256 = str(entry.get("sha256") or "").strip().lower()
        name_cell = f"[`{file_name}`]({download_url})"
        desc_cell = f"**{escape_markdown_text(display_name)}**<br>`{plugin_id}`"
        size_cell = f"`{size_mib:.2f} MiB`<br>`{sha256}`"
        rows.append(f"| {name_cell} | {desc_cell} | {abis} | {size_cell} |")
    return "\n".join(rows)


def render_plugin_release(
    template_content: str,
    *,
    release_tag: str,
    commit: str,
    release_summary: str,
    changelog: str,
    assets_table: str,
) -> str:
    normalized_summary = release_summary.strip()
    if not normalized_summary:
        raise ValueError("Plugin release template requires a non-empty release summary")
    normalized_changelog = changelog.strip()
    if not normalized_changelog:
        raise ValueError("Plugin release template requires a non-empty changelog")
    replacements = {
        "{{VERSION}}": release_tag,
        "{{COMMIT_SHA}}": commit,
        "{{RELEASE_SUMMARY}}": normalized_summary,
        "{{CHANGELOG}}": normalized_changelog,
        "{{PLUGIN_ASSETS_TABLE}}": assets_table.strip(),
    }
    output = template_content
    for token, value in replacements.items():
        output = output.replace(token, value)
    unresolved = sorted(set(re.findall(r"\{\{[A-Z0-9_]+\}\}", output)))
    if unresolved:
        raise ValueError(f"Unresolved plugin release template tokens: {', '.join(unresolved)}")
    return output.rstrip() + "\n"


def generate_plugin_notes(
    *,
    plugin_selection: str,
    repo_root: Path,
    main_repository_url: str,
    plugin_repo: str,
    release_tag: str,
    commit: str,
    catalog_data: dict,
    manual_summary: str = "",
    baseline_commit: str = "",
    use_llm: bool = True,
    fetch_releases: bool = True,
    releases: list[dict] | None = None,
    config: dict | None = None,
    slots: list[llm_providers.ProviderSlot] | None = None,
) -> base_notes.GenerationResult:
    config = config if config is not None else load_plugin_config()
    main_repository_url = main_repository_url.rstrip("/")
    manual_summary = manual_summary.strip()
    log: list[str] = []
    warnings: list[str] = []

    baseline = resolve_plugin_baseline(
        repo_root,
        commit,
        plugin_repo,
        release_tag,
        explicit_baseline=baseline_commit,
        releases=releases,
        fetch_releases=fetch_releases,
    )
    context = build_plugin_context(
        repo_root,
        config,
        plugin_selection=plugin_selection,
        release_tag=release_tag,
        commit=commit,
        catalog_data=catalog_data,
        baseline=baseline,
    )

    override = repo_root / ".github" / PLUGIN_OVERRIDE_SUBDIR[0] / PLUGIN_OVERRIDE_SUBDIR[1] / f"{release_tag}.md"
    if override.is_file():
        changelog = override.read_text(encoding="utf-8").rstrip() + "\n"
        summary = manual_summary or fallback_plugin_summary(catalog_data, changelog, release_tag)
        return base_notes.GenerationResult(
            changelog=changelog,
            summary=summary,
            source=f"手写覆盖文件 {override.name}",
            log=log,
            warnings=warnings,
            previous_tag=baseline.commit,
            commit_count=len(context.commits),
        )

    receipt = None
    classified: dict = {}
    if use_llm and context.commits:
        if slots is None:
            slots, problems = llm_providers.load_slots()
            warnings.extend(problems)
        if not slots:
            warnings.append("未配置任何 RELEASE_NOTES_LLM_<N>_API_KEY，直接使用规则版。")
        else:
            outcome = base_notes.generate_with_llm(context, config, slots, log, warnings, classified)
            if classified:
                receipt = release_notes_receipt.create(context, config, TEMPLATES_DIR, classified)
            if outcome is not None:
                notes, label = outcome
                summary = manual_summary or "".join(notes.summary)
                return base_notes.GenerationResult(
                    changelog=base_notes.render_changelog(notes, context, main_repository_url),
                    summary=summary,
                    source=label,
                    log=log,
                    warnings=warnings,
                    previous_tag=baseline.commit,
                    commit_count=len(context.commits),
                    reuse_receipt=receipt,
                )
            warnings.append("所有模型槽位均失败，已回退为规则版。")
    elif use_llm and not context.commits:
        log.append("选定插件路径无新增提交，跳过模型调用。")

    changelog = fallback_plugin_changelog(context, main_repository_url)
    summary = manual_summary or fallback_plugin_summary(catalog_data, changelog, release_tag)
    return base_notes.GenerationResult(
        changelog=changelog,
        summary=summary,
        source="规则版",
        log=log,
        warnings=warnings,
        previous_tag=baseline.commit,
        commit_count=len(context.commits),
        reuse_receipt=receipt,
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--plugin", required=True, choices=tuple(PLUGIN_MODULE_PATHSPECS))
    parser.add_argument("--repo-root", required=True, type=Path)
    parser.add_argument("--main-repository-url", required=True)
    parser.add_argument("--plugin-repo", required=True)
    parser.add_argument("--release-tag", required=True)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--catalog-entries", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--template", type=Path, default=TEMPLATES_DIR / PLUGIN_TEMPLATE_NAME)
    parser.add_argument("--changelog-output", type=Path)
    parser.add_argument("--summary-output", type=Path)
    parser.add_argument("--report-output", type=Path)
    parser.add_argument("--summary", default="")
    parser.add_argument("--baseline-commit", default="")
    parser.add_argument("--no-llm", action="store_true")
    args = parser.parse_args()

    logging.basicConfig(level=logging.INFO, format="[plugin-release-notes] %(message)s")
    repo_root = args.repo_root.resolve()
    target_sha = _git_verify_commit(repo_root, args.commit)
    if target_sha is None:
        raise SystemExit(f"Invalid target commit: {args.commit}")
    catalog_data = json.loads(args.catalog_entries.read_text(encoding="utf-8"))

    result = generate_plugin_notes(
        plugin_selection=args.plugin,
        repo_root=repo_root,
        main_repository_url=args.main_repository_url,
        plugin_repo=args.plugin_repo,
        release_tag=args.release_tag,
        commit=target_sha,
        catalog_data=catalog_data,
        manual_summary=args.summary,
        baseline_commit=args.baseline_commit,
        use_llm=not args.no_llm,
    )
    if not result.summary.strip():
        raise SystemExit("Plugin release summary is empty.")

    template_content = args.template.read_text(encoding="utf-8")
    assets_table = render_plugin_assets_table(catalog_data, args.plugin_repo)
    rendered = render_plugin_release(
        template_content,
        release_tag=args.release_tag,
        commit=target_sha,
        release_summary=result.summary,
        changelog=result.changelog,
        assets_table=assets_table,
    )

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(rendered, encoding="utf-8", newline="\n")
    if args.changelog_output is not None:
        args.changelog_output.parent.mkdir(parents=True, exist_ok=True)
        args.changelog_output.write_text(result.changelog, encoding="utf-8", newline="\n")
    if args.summary_output is not None:
        args.summary_output.parent.mkdir(parents=True, exist_ok=True)
        args.summary_output.write_text(result.summary.strip() + "\n", encoding="utf-8", newline="\n")
    if args.report_output is not None:
        with args.report_output.open("a", encoding="utf-8", newline="\n") as report:
            report.write(base_notes.render_report(result, f"plugin:{args.plugin}", args.release_tag))
    for warning in result.warnings:
        print(f"::warning title=Plugin release notes::{warning}")
    print(f"Plugin release notes source: {result.source}", file=sys.stderr)


if __name__ == "__main__":
    main()
