from __future__ import annotations

from pathlib import Path
import unittest

from prepare_release_announcement import prepare_announcement
from render_release_template import render_release


class RenderReleaseTemplateTest(unittest.TestCase):
    def test_renders_stable_summary_changelog_and_asset_identity(self) -> None:
        content = (
            "# {{VERSION}}\n\n{{RELEASE_SUMMARY}}\n\n{{CHANGELOG}}\n\n"
            "{{APK_FILENAME}} {{APK_SHA256}} {{COMMIT_SHA}} {{RELEASE_DATE}}\n"
        )
        rendered = render_release(
            content,
            version="v1.0.8",
            commit="a" * 40,
            release_date="2026-08-27",
            sha256="B" * 64,
            apk_filename="module.apk",
            release_summary="  稳定版概述。  ",
            changelog="- 更新内容",
        )
        self.assertIn("稳定版概述。", rendered)
        self.assertIn("- 更新内容", rendered)
        self.assertIn("b" * 64, rendered)
        self.assertNotIn("{{", rendered)

    def test_rejects_missing_stable_summary(self) -> None:
        with self.assertRaisesRegex(ValueError, "release summary"):
            render_release(
                "{{RELEASE_SUMMARY}}",
                version="v1.0.8",
                commit="a" * 40,
                release_date="2026-08-27",
                sha256="b" * 64,
                apk_filename="module.apk",
                release_summary="   ",
            )

    def test_rejects_unresolved_tokens(self) -> None:
        with self.assertRaisesRegex(ValueError, "Unresolved"):
            render_release(
                "{{UNKNOWN_TOKEN}}",
                version="v1.0.8",
                commit="a" * 40,
                release_date="2026-08-27",
                sha256="b" * 64,
                apk_filename="module.apk",
            )

    def test_stable_template_includes_plugin_ecosystem_footer_and_survives_budget_split(self) -> None:
        template_path = Path(__file__).resolve().with_name("stable.md")
        rendered = render_release(
            template_path.read_text(encoding="utf-8"),
            version="v1.2.0",
            commit="a" * 40,
            release_date="2026-10-13",
            sha256="b" * 64,
            apk_filename="Bilibili_Innocent_Lab-v1.2.0-aaaaaaaa.apk",
            release_summary="本版本完成功能整合与稳定性优化。支持更多插件扩展能力。",
            changelog="### ✨ 新增\n\n- 新增多项功能支持",
        )
        self.assertNotIn("{{", rendered)
        self.assertIn("### 🧩 插件生态", rendered)
        self.assertLess(rendered.index("### 📮 反馈"), rendered.index("### 🧩 插件生态"))
        self.assertIn("[jichuo1/Bilibili_Innocent_Lab_Plugins](https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugins) （", rendered)
        self.assertIn("[jichuo1/Bilibili_Innocent_Lab_Plugin_Standard](https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard) （", rendered)
        self.assertIn("官方签名的语音增强、视频插帧、AI 评论分类、商单跳过等 `.bilp` 扩展包及在线目录", rendered)
        self.assertIn("面向开发者的插件开发规范、架构说明、API 与权限能力、`.bilp` 打包与插件组格式文档", rendered)

        oversized = render_release(
            template_path.read_text(encoding="utf-8"),
            version="v1.2.0",
            commit="a" * 40,
            release_date="2026-10-13",
            sha256="b" * 64,
            apk_filename="Bilibili_Innocent_Lab-v1.2.0-aaaaaaaa.apk",
            release_summary="本版本完成功能整合与稳定性优化。支持更多插件扩展能力。",
            changelog="### ✨ 新增\n\n" + "\n".join(f"- 更新条目 {i}：用于触发长度限制的补充说明。" for i in range(60)),
        )
        public, full = prepare_announcement(oversized, "https://github.com/jichuo1/Bilibili_Innocent_Lab", "v1.2.0", budget=1500)
        self.assertIsNotNone(full)
        self.assertLessEqual(len(public), 1500)
        for text in (public, full):
            self.assertIn("### 🧩 插件生态", text)
            self.assertIn("https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugins", text)
            self.assertIn("https://github.com/jichuo1/Bilibili_Innocent_Lab_Plugin_Standard", text)


if __name__ == "__main__":
    unittest.main()
