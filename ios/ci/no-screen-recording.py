"""Turns off Xcode's own screen recording of the UI tests in a built .xctestrun file.

By default Xcode films every test and throws the film away when the test passes. On a CI Mac that slows each test and
adds about a minute after the last one. The pictures the tests take themselves are kept as before.
"""
import plistlib
import sys


def targets(node):
    if isinstance(node, dict):
        if "TestBundlePath" in node:
            yield node
        for value in node.values():
            yield from targets(value)
    elif isinstance(node, list):
        for value in node:
            yield from targets(value)


for path in sys.argv[1:]:
    with open(path, "rb") as file:
        run = plistlib.load(file)
    found = list(targets(run))
    if not found:
        raise SystemExit(f"No test target in {path}")
    for target in found:
        print(f"{path}: was", target.get("PreferredScreenCaptureFormat"), target.get("SystemAttachmentLifetime"))
        target["PreferredScreenCaptureFormat"] = "screenshots"
        target["SystemAttachmentLifetime"] = "keepNever"
    with open(path, "wb") as file:
        plistlib.dump(run, file)
