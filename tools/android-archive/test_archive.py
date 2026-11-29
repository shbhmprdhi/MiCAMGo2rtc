import os
from pathlib import Path
import tempfile
import time
from types import SimpleNamespace
import unittest
from archive import destination, local_ip, save_clip, safe_name

class FakeSMB:
    def __init__(self, data=b"video", fail=False, changed=False):
        self.data, self.fail, self.changed = data, fail, changed
        self.info = SimpleNamespace(file_size=5, last_write_time=int(time.time())-600)
    def retrieveFile(self, share, remote, out, timeout):
        out.write(self.data)
        if self.fail:
            raise OSError("interrupted")
        return None, len(self.data)
    def getAttributes(self, share, remote, timeout):
        return SimpleNamespace(file_size=6 if self.changed else 5,
                               last_write_time=self.info.last_write_time)

class ArchiveTests(unittest.TestCase):
    def test_paths(self):
        for name in ("..", ".", "/tmp", "a\\b", "a:b", "a\x00b"):
            self.assertFalse(safe_name(name))
        self.assertEqual(local_ip("192.168.1.10"), "192.168.1.10")
        with self.assertRaises(ValueError):
            local_ip("8.8.8.8")
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root/"link").symlink_to(root)
            with self.assertRaises(ValueError):
                destination(root, ("link", "a.mp4"))

    def test_copy_duplicate_conflict(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)/"cam"/"a.mp4"
            s = FakeSMB()
            def copy():
                return save_clip(s, "share", "/a.mp4", path, s.info, time.time())
            self.assertEqual(copy(), "copied")
            self.assertEqual(path.read_bytes(), b"video")
            self.assertEqual(copy(), "existing")
            path.write_bytes(b"different")
            self.assertEqual(copy(), "conflict")
            self.assertEqual(path.read_bytes(), b"different")

    def test_incomplete_changed_interrupted(self):
        for server, expected in ((FakeSMB(b"vid"), "incomplete"), (FakeSMB(changed=True), "changed"), (FakeSMB(fail=True), None)):
            with tempfile.TemporaryDirectory() as folder:
                path = Path(folder)/"a.mp4"
                def copy():
                    return save_clip(server, "share", "/a.mp4", path, server.info, time.time())
                if expected is None:
                    with self.assertRaises(OSError):
                        copy()
                else:
                    self.assertEqual(copy(), expected)
                self.assertFalse(path.exists())
                self.assertEqual(list(Path(folder).iterdir()), [])

    def test_recent(self):
        with tempfile.TemporaryDirectory() as folder:
            s = FakeSMB()
            s.info.last_write_time = int(time.time())
            self.assertEqual(save_clip(s, "share", "/a.mp4", Path(folder)/"a.mp4", s.info, time.time()), "pending")

if __name__ == "__main__":
    unittest.main()
