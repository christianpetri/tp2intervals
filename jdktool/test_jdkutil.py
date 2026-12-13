import os
from pathlib import Path
import tempfile
import unittest
import zipfile

from jdkutil import Jdk


class JdkExtractionTest(unittest.TestCase):
    def test_extracts_jdk_and_preserves_executable_on_unix(self):
        with tempfile.TemporaryDirectory() as temp_dir:
            root = Path(temp_dir)
            archive = root / "jdk.zip"
            java = zipfile.ZipInfo("runtime/bin/java")
            java.create_system = 3
            java.external_attr = 0o100755 << 16
            with zipfile.ZipFile(archive, "w") as file:
                file.writestr(java, "java")

            jdk = Jdk("jre", "21", "win" if os.name == "nt" else "linux", "x64", "", "")
            jdk.zip_full_path = str(archive)
            jdk.unzip_path = str(root / "output")
            jdk.unzip()
            jdk.fix_permissions()

            extracted = root / "output" / "jdk" / "bin" / "java"
            self.assertEqual(extracted.read_text(), "java")
            if os.name != "nt":
                self.assertTrue(extracted.stat().st_mode & 0o111)


if __name__ == "__main__":
    unittest.main()
