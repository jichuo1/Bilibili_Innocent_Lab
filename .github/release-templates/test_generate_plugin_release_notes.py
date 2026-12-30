from __future__ import annotations

import json
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import generate_plugin_release_notes as plugin_notes
import llm_providers
import prepare_release_announcement

MAIN_REPO_URL = "https://github.com/jichuo1/Bilibili_Innocent_Lab"
PLUGIN_REPO = "jichuo1/Bilibili_Innocent_Lab_Plugins"


def _sample_catalog() -> dict:
    return {
        "schemaVersion": 1,
        "generatedAt": "2026-11-29T13:20:00Z",
        "repository": PLUGIN_REPO,
        "plugins": [
            {
                "pluginId": "com.bilab.plugin.audio.ort",
                "displayName": "GTCRN ONNX Runtime Audio Enhancer",
                "displayNameZh": "GTCRN 神经网络语音增强（ONNX Runtime）",
                "summaryZh": "提供 GTCRN DNS3 ONNX 模型与 ONNX Runtime 原生运行时，启用播放器神经降噪与人声增强。",
                "versionCode": 2,
                "versionName": "1.1.0",
                "minHostVersionCode": 1,
                "minApiLevel": 1,
                "maxApiLevel": 1,
                "supportedAbis": ["arm64-v8a", "armeabi-v7a"],
                "fileName": "bilab-audio-ort-v1.1.0.bilp",
                "sizeBytes": 24803082,
                "sha256": "a" * 64,
                "releaseTag": "v1.1.0",
                "downloadUrls": [
                    f"https://github.com/{PLUGIN_REPO}/releases/download/v1.1.0/bilab-audio-ort-v1.1.0.bilp"
                ],
            }
        ],
    }


def _git(repo: Path, *args: str) -> str:
    return subprocess.check_output(
        ["git", *args],
        cwd=repo,
        text=True,
        encoding="utf-8",
    ).strip()


def _init_git_repo(root: Path) -> None:
    _git(root, "init", "-q")
    _git(root, "config", "user.name", "Test User")
    _git(root, "config", "user.email", "test@example.com")


def _commit_file(repo: Path, rel_path: str, content: str, message: str) -> str:
    target = repo / rel_path
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(content, encoding="utf-8")
    _git(repo, "add", rel_path)
    _git(repo, "commit", "-q", "-m", message)
    return _git(repo, "rev-parse", "HEAD")


class PluginWorkflowContractTest(unittest.TestCase):
    def test_plugin_workflow_wires_llm_secrets_history_and_announcement(self) -> None:
        workflows = Path(__file__).resolve().parents[1] / "workflows"
        text = (workflows / "build-media-plugins.yml").read_text(encoding="utf-8")

        self.assertIn("fetch-depth: 0", text)
        self.assertIn("generate_plugin_release_notes.py", text)
        self.assertLess(text.index("prepare_release_announcement.py"), text.index("gh release create"))
        self.assertIn("sha256sum RELEASE_NOTES_FULL.md", text)
        self.assertIn("gh release edit \"$release_tag\"", text)
        self.assertIn('--notes-file "$dist_dir/RELEASE_NOTES.md"', text)
        self.assertNotIn('--notes-file "$dist_dir/SHA256SUMS.txt"', text)

        self.assertIn("plugin-repo-checkout/scripts/sync_readme.py", text)
        self.assertIn('--standards-repo "jichuo1/Bilibili_Innocent_Lab_Plugin_Standard"', text)
        self.assertIn("--check", text)
        self.assertIn("sync_files=(catalog.json)", text)
        self.assertIn("sync_files+=(README.md)", text)
        self.assertLess(
            text.index("merge_catalog.py \\\n            --validate"),
            text.index("plugin-repo-checkout/scripts/sync_readme.py"),
        )
        self.assertLess(
            text.index("plugin-repo-checkout/scripts/sync_readme.py"),
            text.index('git -C plugin-repo-checkout add -- "${sync_files[@]}"'),
        )

        self.assertIn('release_tag="comment-classifier-$release_tag"', text)
        self.assertIn('release_tag="comment-visibility-$release_tag"', text)
        self.assertIn('release_tag="audio-ort-$release_tag"', text)
        self.assertIn('release_tag="sponsorblock-$release_tag"', text)
        self.assertIn('release_tag="visual-sr-cls-$release_tag"', text)
        self.assertIn('git check-ref-format "refs/tags/$release_tag"', text)
        self.assertIn('python3 - "$dist_dir" "$INPUT_PLUGIN_REPO" "$BILP_RELEASE_TAG"', text)
        self.assertEqual(text.count('release_tag="$BILP_RELEASE_TAG"'), 2)
        source = "Bilibili_Innocent_Lab/plugins/comment-classifier"
        self.assertIn(source, plugin_notes.plugin_pathspecs("comment-classifier"))
        self.assertIn(source, plugin_notes.plugin_pathspecs("all"))
        cv_source = "Bilibili_Innocent_Lab/plugins/comment-visibility"
        self.assertIn(cv_source, plugin_notes.plugin_pathspecs("comment-visibility"))
        self.assertIn(cv_source, plugin_notes.plugin_pathspecs("all"))
        sb_source = "Bilibili_Innocent_Lab/plugins/sponsorblock"
        self.assertIn(sb_source, plugin_notes.plugin_pathspecs("sponsorblock"))
        self.assertIn(sb_source, plugin_notes.plugin_pathspecs("all"))
        sr_source = "Bilibili_Innocent_Lab/plugins/visual-sr-cls"
        self.assertIn(sr_source, plugin_notes.plugin_pathspecs("visual-sr-cls"))
        self.assertIn(sr_source, plugin_notes.plugin_pathspecs("all"))

        for slot in (1, 2, 3):
            prefix = f"RELEASE_NOTES_LLM_{slot}_"
            with self.subTest(slot=slot):
                self.assertIn(f"{prefix}API_KEY: ${{{{ secrets.{prefix}API_KEY }}}}", text)
                self.assertIn(
                    f"{prefix}BASE_URL: ${{{{ secrets.{prefix}BASE_URL || vars.{prefix}BASE_URL }}}}", text
                )
                self.assertNotIn(f"vars.{prefix}API_KEY", text)
                for suffix in ("HEADERS_JSON", "BODY_JSON"):
                    self.assertIn(f"{prefix}{suffix}: ${{{{ secrets.{prefix}{suffix} }}}}", text)
                    self.assertNotIn(f"vars.{prefix}{suffix}", text)

    def test_plugin_workflow_uses_isolated_gradle_cache_scope_with_main_fallback(self) -> None:
        github_dir = Path(__file__).resolve().parents[1]
        workflow = (github_dir / "workflows" / "build-media-plugins.yml").read_text(encoding="utf-8")
        cache_action = (github_dir / "actions" / "gradle-cache" / "action.yml").read_text(encoding="utf-8")

        self.assertIn("scope: media-plugins", workflow)
        self.assertIn("id: build_plugins", workflow)
        self.assertIn("actions/cache/save@55cc8345863c7cc4c66a329aec7e433d2d1c52a9", workflow)
        self.assertIn("key: ${{ steps.gradle-cache.outputs.key }}", workflow)
        self.assertIn("github.repository == 'jichuo1/Bilibili_Innocent_Lab'", workflow)
        self.assertIn("github.ref == 'refs/heads/main'", workflow)
        self.assertIn("steps.build_plugins.outcome == 'success'", workflow)
        self.assertLess(
            workflow.index("Package and validate official media plugins"),
            workflow.index("Save verified media-plugin Gradle snapshot"),
        )
        self.assertLess(
            workflow.index("Save verified media-plugin Gradle snapshot"),
            workflow.index("Publish release and update catalog.json in independent plugin repo"),
        )

        self.assertIn("scope:", cache_action)
        self.assertIn("CACHE_SCOPE: ${{ inputs.scope }}", cache_action)
        self.assertIn('prefix="bil-gradle-v1-${CACHE_SCOPE}-${RUNNER_OS}-${RUNNER_ARCH}-jdk25-${COMPATIBILITY}-"', cache_action)
        self.assertIn('base_prefix="bil-gradle-v1-${RUNNER_OS}-${RUNNER_ARCH}-jdk25-${COMPATIBILITY}-"', cache_action)
        self.assertIn("restore-keys: ${{ steps.identity.outputs.restore_keys }}", cache_action)


class PluginReleaseNotesGenerationTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tempdir = tempfile.TemporaryDirectory()
        self.repo = Path(self.tempdir.name)
        _init_git_repo(self.repo)
        self.base_sha = _commit_file(
            self.repo,
            "Bilibili_Innocent_Lab/plugins/audio-ort/src/AudioEngine.kt",
            "class AudioEngine { val version = 1 }\n",
            "feat(plugin): 发布初始音频插件能力",
        )
        _commit_file(
            self.repo,
            "Bilibili_Innocent_Lab/app/src/main/MainActivity.kt",
            "class MainActivity {}\n",
            "fix(ui): 与插件无关的主模块界面修复",
        )
        self.audio_fix_sha = _commit_file(
            self.repo,
            "Bilibili_Innocent_Lab/plugins/audio-ort/src/AudioEngine.kt",
            "class AudioEngine { val version = 2; fun denoise() = true }\n",
            "fix(player): 修复高采样率下语音降噪杂音问题",
        )
        self.rife_feat_sha = _commit_file(
            self.repo,
            "Bilibili_Innocent_Lab/plugins/frame-rife/src/RifeEngine.kt",
            "class RifeEngine { fun interpolate() = true }\n",
            "feat(player): 新增插帧 Vulkan 自适应场景切换",
        )

    def tearDown(self) -> None:
        self.tempdir.cleanup()

    def test_baseline_resolution_uses_provenance_comment_and_scopes_commits(self) -> None:
        releases = [
            {
                "tag_name": "v1.0.0",
                "draft": False,
                "body": f"发布说明正文\n<!-- bilab-plugin-source-commit: {self.base_sha} -->\n",
            },
            {
                "tag_name": "v1.2.0",
                "draft": False,
                "body": f"未来版本\n<!-- bilab-plugin-source-commit: {self.rife_feat_sha} -->\n",
            },
        ]
        baseline = plugin_notes.resolve_plugin_baseline(
            self.repo,
            self.rife_feat_sha,
            PLUGIN_REPO,
            "v1.1.0",
            releases=releases,
            fetch_releases=False,
        )
        self.assertEqual(self.base_sha, baseline.commit)
        self.assertEqual("v1.0.0", baseline.release_tag)

        config = plugin_notes.load_plugin_config()
        ctx_audio = plugin_notes.build_plugin_context(
            self.repo,
            config,
            plugin_selection="audio-ort",
            release_tag="v1.1.0",
            commit=self.rife_feat_sha,
            catalog_data=_sample_catalog(),
            baseline=baseline,
        )
        self.assertEqual([self.audio_fix_sha], [c.sha for c in ctx_audio.commits])

        ctx_all = plugin_notes.build_plugin_context(
            self.repo,
            config,
            plugin_selection="all",
            release_tag="v1.1.0",
            commit=self.rife_feat_sha,
            catalog_data=_sample_catalog(),
            baseline=baseline,
        )
        self.assertEqual([self.audio_fix_sha, self.rife_feat_sha], [c.sha for c in ctx_all.commits])

    def test_ai_generation_reuses_bil_validation_repair_and_template(self) -> None:
        slot = llm_providers.ProviderSlot(1, "openai", "https://api.openai.com/v1", "gpt-test", "sk-test")
        bad_payload = json.dumps(
            {
                "summary": ["Gradle 构建已通过，优化了语音增强表现。"],
                "items": [
                    {
                        "category": "fixed",
                        "group": "语音增强",
                        "text": "修复 AudioEngine.kt 高采样率下的语音降噪杂音问题",
                        "commits": [self.audio_fix_sha[:7]],
                    }
                ],
                "maintenance": [],
            },
            ensure_ascii=False,
        )
        good_payload = json.dumps(
            {
                "summary": [
                    "本次对 GTCRN 神经网络语音增强运行时进行了优化，提升了高采样率播放场景的稳定性。",
                    "同时完善了底层兼容细节，使各常见音频采样配置下的降噪输出更加均衡。",
                ],
                "items": [
                    {
                        "category": "fixed",
                        "group": "语音增强",
                        "text": "修复部分高采样率视频开启「语音增强」后出现细微杂音的问题",
                        "commits": [self.audio_fix_sha[:7]],
                    }
                ],
                "maintenance": [],
            },
            ensure_ascii=False,
        )
        releases = [
            {
                "tag_name": "v1.0.0",
                "draft": False,
                "body": f"旧正文\n<!-- bilab-plugin-source-commit: {self.base_sha} -->",
            }
        ]
        with mock.patch.object(llm_providers, "complete", side_effect=[bad_payload, good_payload]) as called:
            result = plugin_notes.generate_plugin_notes(
                plugin_selection="audio-ort",
                repo_root=self.repo,
                main_repository_url=MAIN_REPO_URL,
                plugin_repo=PLUGIN_REPO,
                release_tag="v1.1.0",
                commit=self.rife_feat_sha,
                catalog_data=_sample_catalog(),
                fetch_releases=False,
                releases=releases,
                slots=[slot],
            )
        self.assertEqual(2, called.call_count)
        self.assertIn("槽位 1", result.source)
        self.assertIn("修复部分高采样率视频开启「语音增强」后出现细微杂音的问题", result.changelog)
        self.assertIn(f"{MAIN_REPO_URL}/compare/{self.base_sha}...{self.rife_feat_sha}", result.changelog)

        template = (plugin_notes.TEMPLATES_DIR / plugin_notes.PLUGIN_TEMPLATE_NAME).read_text(encoding="utf-8")
        assets_table = plugin_notes.render_plugin_assets_table(_sample_catalog(), PLUGIN_REPO)
        rendered = plugin_notes.render_plugin_release(
            template,
            release_tag="v1.1.0",
            commit=self.rife_feat_sha,
            release_summary=result.summary,
            changelog=result.changelog,
            assets_table=assets_table,
        )
        self.assertIn("## 🧩 Bilibili Innocent Lab Plugins v1.1.0", rendered)
        self.assertIn("https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugins", rendered)
        self.assertIn("https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard", rendered)
        self.assertIn(f"<!-- bilab-plugin-source-commit: {self.rife_feat_sha} -->", rendered)
        self.assertIn("bilab-audio-ort-v1.1.0.bilp", rendered)
        self.assertIn("a" * 64, rendered)

    def test_fallback_override_and_oversized_announcement_budget(self) -> None:
        result = plugin_notes.generate_plugin_notes(
            plugin_selection="audio-ort",
            repo_root=self.repo,
            main_repository_url=MAIN_REPO_URL,
            plugin_repo=PLUGIN_REPO,
            release_tag="v1.1.0",
            commit=self.rife_feat_sha,
            catalog_data=_sample_catalog(),
            baseline_commit=self.base_sha,
            use_llm=False,
            fetch_releases=False,
        )
        self.assertEqual("规则版", result.source)
        self.assertIn("### 🛠️ 修复", result.changelog)
        self.assertIn(f"/commit/{self.audio_fix_sha}", result.changelog)
        self.assertNotIn(f"/commit/{self.rife_feat_sha}", result.changelog)
        self.assertIn(f"...{self.rife_feat_sha})", result.changelog)
        self.assertIn("GTCRN 神经网络语音增强（ONNX Runtime）", result.summary)

        override_file = self.repo / ".github" / "release-notes" / "plugins" / "v1.1.0.md"
        override_file.parent.mkdir(parents=True, exist_ok=True)
        override_file.write_text("### ✨ 新增\n\n- 手写插件说明\n", encoding="utf-8")
        overridden = plugin_notes.generate_plugin_notes(
            plugin_selection="audio-ort",
            repo_root=self.repo,
            main_repository_url=MAIN_REPO_URL,
            plugin_repo=PLUGIN_REPO,
            release_tag="v1.1.0",
            commit=self.rife_feat_sha,
            catalog_data=_sample_catalog(),
            manual_summary="手写概述第一句。手写概述第二句。",
            use_llm=True,
            fetch_releases=False,
        )
        self.assertEqual("手写覆盖文件 v1.1.0.md", overridden.source)
        self.assertIn("手写插件说明", overridden.changelog)

        template = (plugin_notes.TEMPLATES_DIR / plugin_notes.PLUGIN_TEMPLATE_NAME).read_text(encoding="utf-8")
        huge_changelog = "### ✨ 新增\n\n" + ("- " + "测试插件功能改进条目" * 80 + "\n") * 200
        huge_body = plugin_notes.render_plugin_release(
            template,
            release_tag="v1.1.0",
            commit=self.rife_feat_sha,
            release_summary="本次插件发布概述。请核对详细变更。",
            changelog=huge_changelog,
            assets_table=plugin_notes.render_plugin_assets_table(_sample_catalog(), PLUGIN_REPO),
        )
        public_body, full_body = prepare_release_announcement.prepare_announcement(
            huge_body,
            f"https://github.com/{PLUGIN_REPO}",
            "v1.1.0",
        )
        self.assertIsNotNone(full_body)
        self.assertLessEqual(len(public_body), prepare_release_announcement.BODY_BUDGET)
        self.assertIn("### 📦 下载", public_body)
        self.assertIn(f"<!-- bilab-plugin-source-commit: {self.rife_feat_sha} -->", public_body)


if __name__ == "__main__":
    unittest.main()
