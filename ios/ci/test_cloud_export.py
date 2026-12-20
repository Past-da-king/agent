import plistlib
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from cloud_export import verify


class ExportTests(unittest.TestCase):
    @patch("cloud_export.subprocess.check_output")
    def test_missing_group_blocks_upload(self, codesign):
        with tempfile.TemporaryDirectory() as tmp:
            app = Path(tmp)
            (app / "Info.plist").write_bytes(plistlib.dumps(
                dict(CFBundleIdentifier="example", CFBundleVersion="18.1")))
            src = app / "App.entitlements"
            group = {"com.apple.security.application-groups": ["group.example"]}
            src.write_bytes(plistlib.dumps(group))
            signed = {"application-identifier": "TEAM.example",
                      "com.apple.developer.team-identifier": "TEAM"}
            codesign.return_value = plistlib.dumps(signed)
            with self.assertRaisesRegex(ValueError, "application-groups"):
                verify(app, src, "TEAM", "18.1")
            codesign.return_value = plistlib.dumps({**signed, **group})
            verify(app, src, "TEAM", "18.1")
            codesign.assert_called_with(
                ["codesign", "--display", "--entitlements", "-", "--xml", app])


if __name__ == "__main__":
    unittest.main()
