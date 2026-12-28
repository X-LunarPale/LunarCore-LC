"""Regression checks for release license inputs and packaged JAR metadata."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("release_packaging", ROOT / "package-release.py")
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)


class ReleasePackagingTests(unittest.TestCase):
    def test_source_includes_renamed_license_and_scope(self):
        included = {path.relative_to(ROOT).as_posix() for path in release.release_source_files()}
        self.assertIn("MITNC-1.0", included)
        self.assertIn("LICENSE-GPL-3.0", included)
        self.assertIn("docs/zh-CN/LICENSE-MIGRATION.md", included)
        self.assertIn("tools/test-release-packaging.py", included)
        self.assertIn("LICENSE", included)
        self.assertEqual(
            (ROOT / "LICENSE").read_text(encoding="utf-8"),
            (ROOT / "MITNC-1.0").read_text(encoding="utf-8"),
        )

    def test_current_download_guides_use_release_version(self):
        version = release.legacy.build_property("lcVersion")
        for name in ("README.md", "README.en.md", "module-market/README.md", "module-market/README.en.md"):
            with self.subTest(name=name):
                text = (ROOT / name).read_text(encoding="utf-8")
                self.assertIn(f"/releases/tag/v{version}", text)
                self.assertIn(f"/releases/download/v{version}/LunarCore-{version}.jar", text)
                self.assertIn("](MITNC-1.0)" if "/" not in name else "](../MITNC-1.0)", text)
                if name.startswith("module-market/"):
                    for entry in json.loads((ROOT / "module-market/catalog.json").read_text(encoding="utf-8")):
                        self.assertIn(f"/releases/download/v{version}/lc-{entry['id']}.jar)", text)

    def make_jar(self, directory, primary, *, project_license=True):
        path = Path(directory) / "module.jar"
        with zipfile.ZipFile(path, "w") as archive:
            archive.writestr("META-INF/LICENSE", (ROOT / primary).read_bytes())
            if project_license:
                archive.writestr("META-INF/LICENSE-PROJECT", (ROOT / "MITNC-1.0").read_bytes())
            archive.writestr("META-INF/LICENSE-GPL-3.0", (ROOT / "LICENSE-GPL-3.0").read_bytes())
            archive.writestr("META-INF/LICENSE-SCOPE.md", (ROOT / "docs/zh-CN/LICENSE-MIGRATION.md").read_bytes())
        return path

    def test_gpl_projects_retain_primary_license(self):
        with tempfile.TemporaryDirectory() as directory:
            path = self.make_jar(directory, "LICENSE-GPL-3.0")
            for project in release.GPL_PROJECTS:
                with self.subTest(project=project):
                    release.validate_jar_license(path, project)

    def test_authorized_modules_include_mitnc_primary(self):
        with tempfile.TemporaryDirectory() as directory:
            path = self.make_jar(directory, "MITNC-1.0")
            release.validate_jar_license(path, "lc-essentials")

    def test_missing_license_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            path = self.make_jar(directory, "MITNC-1.0", project_license=False)
            with self.assertRaises(KeyError):
                release.validate_jar_license(path, "lc-essentials")

    def test_wrong_primary_license_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            path = self.make_jar(directory, "MITNC-1.0")
            with self.assertRaisesRegex(ValueError, "License scope mismatch"):
                release.validate_jar_license(path, "lc-core")


if __name__ == "__main__":
    unittest.main()
