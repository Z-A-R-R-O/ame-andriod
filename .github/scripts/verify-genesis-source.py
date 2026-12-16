#!/usr/bin/env python3
"""Verify immutable OpenDroid upstream provenance and downstream Ame policy."""
import subprocess
import sys

EXPECTED_UPSTREAM_COMMIT = "d2e5f32c82243b371c0cd6aafdb3a860b50e8f67"
EXPECTED_UPSTREAM_TREE = "4a3c91e0d9770c28036a52c192c97f72fd11d8ab"
REQUIRED_UNMODIFIED_FILES = (
    "LICENSE",
)
ALLOWED_DOWNSTREAM_PATHS = frozenset(
    {
        # AME-000 Genesis test compatibility patches
        "app/src/test/java/com/opendroid/ai/core/storage/StorageWorkspaceProviderTest.kt",
        "app/src/test/java/com/opendroid/ai/ui/screens/AutoReplySettingsScreenTest.kt",
        "app/src/test/java/com/opendroid/ai/ui/viewmodel/SettingsViewModelModelSelectionTest.kt",
        # AME-001 PULSE-02 independent application identity
        "app/build.gradle",
        "app/src/main/res/values/strings.xml",
        "app/src/main/java/com/opendroid/ai/core/service/OpenDroidNotificationListener.kt",
        "app/src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/AboutScreen.kt",
        "app/src/main/java/com/opendroid/ai/ui/screens/ChatScreen.kt",
        "app/src/test/java/com/opendroid/ai/AmeIdentityTest.kt",
        # AME-001 PULSE-03 unified audio intelligence core
        "app/src/main/java/com/opendroid/ai/core/voice/AndroidAudioControllers.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/AudioSessionCoordinator.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/AudioSessionModels.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/SpeechRecognitionEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/TextToSpeechEngine.kt",
        "app/src/main/java/com/opendroid/ai/core/voice/WakeWordDetector.kt",
        "app/src/main/java/com/opendroid/ai/di/AppModule.kt",
        "app/src/main/java/com/opendroid/ai/ui/viewmodel/ChatViewModel.kt",
        "app/src/test/java/com/opendroid/ai/core/voice/AudioSessionCoordinatorTest.kt",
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
    for req_path in REQUIRED_UNMODIFIED_FILES:
        license_diff = _git("diff", "--name-only", EXPECTED_UPSTREAM_TREE, head_subtree, "--", req_path)
        if license_diff:
            print(f"ERROR: protected upstream file modified: upstream/opendroid/{req_path}", file=sys.stderr)
            return 1

    diff_raw = _git("diff", "--name-only", EXPECTED_UPSTREAM_TREE, head_subtree)
    changed_files = [line for line in diff_raw.splitlines() if line.strip()]
    unexpected = [path for path in changed_files if path not in ALLOWED_DOWNSTREAM_PATHS]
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

    status = "UNMODIFIED_UPSTREAM" if head_subtree == upstream_tree else "DOWNSTREAM_AME_DEVELOPMENT"
    print(f"Upstream commit: {EXPECTED_UPSTREAM_COMMIT}")
    print(f"Upstream tree: {upstream_tree}")
    print(f"HEAD subtree: {head_subtree}")
    print(f"Source status: {status}")
    if changed_files:
        print("Audited downstream modifications:")
        for path in changed_files:
            print(f"  - upstream/opendroid/{path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(verify_source())
