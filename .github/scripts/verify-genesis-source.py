#!/usr/bin/env python3
"""Verify immutable OpenDroid baseline integrity and audit downstream compatibility patches."""
import subprocess
import sys

EXPECTED_UPSTREAM_COMMIT = "d2e5f32c82243b371c0cd6aafdb3a860b50e8f67"
EXPECTED_UPSTREAM_TREE = "4a3c91e0d9770c28036a52c192c97f72fd11d8ab"
ALLOWED_UPSTREAM_PATCHES = frozenset(
    {
        "app/src/test/java/com/opendroid/ai/core/storage/StorageWorkspaceProviderTest.kt",
        "app/src/test/java/com/opendroid/ai/ui/screens/AutoReplySettingsScreenTest.kt",
        "app/src/test/java/com/opendroid/ai/ui/viewmodel/SettingsViewModelModelSelectionTest.kt",
    }
)


def _git(*args: str) -> str:
    return subprocess.check_output(["git", *args], text=True).strip()


def verify_source() -> int:
    upstream_tree = _git("rev-parse", f"{EXPECTED_UPSTREAM_COMMIT}^{{tree}}")
    if upstream_tree != EXPECTED_UPSTREAM_TREE:
        print(
            f"ERROR: upstream tree mismatch: expected {EXPECTED_UPSTREAM_TREE}, got {upstream_tree}",
            file=sys.stderr,
        )
        return 1

    head_subtree = _git("rev-parse", "HEAD:upstream/opendroid")
    diff_raw = _git("diff", "--name-only", EXPECTED_UPSTREAM_TREE, head_subtree)
    changed_files = [line for line in diff_raw.splitlines() if line.strip()]
    unexpected = [path for path in changed_files if path not in ALLOWED_UPSTREAM_PATCHES]
    if unexpected:
        print(
            "ERROR: unauthorized files differ from pinned OpenDroid upstream:\n  "
            + "\n  ".join(unexpected),
            file=sys.stderr,
        )
        return 1

    dirty = _git("status", "--porcelain", "--", "upstream/opendroid")
    if dirty:
        print(f"ERROR: dirty working tree under upstream/opendroid:\n{dirty}", file=sys.stderr)
        return 1

    status = "UNMODIFIED_UPSTREAM" if head_subtree == upstream_tree else "PATCHED_TEST_COMPATIBILITY_ONLY"
    print(f"Upstream commit: {EXPECTED_UPSTREAM_COMMIT}")
    print(f"Upstream tree: {upstream_tree}")
    print(f"HEAD subtree: {head_subtree}")
    print(f"Source status: {status}")
    if changed_files:
        print("Allowlisted Ame test-compatibility patches:")
        for path in changed_files:
            print(f"  - upstream/opendroid/{path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(verify_source())
