#!/usr/bin/env python3
"""Experimental test-fixture correction, never alters production or committed upstream."""
from pathlib import Path

path = Path("app/src/test/java/com/opendroid/ai/ui/screens/AutoReplySettingsScreenTest.kt")
original = path.read_text(encoding="utf-8")
old = """    private fun newRepository() = SettingsRepository(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            produceFile = {
                Files.createTempDirectory("opendroid-auto-reply-test")
                    .resolve("settings.preferences_pb")
                    .toFile()
            }
        ),
        providerCredentialStore = NoCredentials,
        runStartupMigration = false
    )"""
new = """    private fun newRepository(): SettingsRepository {
        // DataStore requires its file supplier to return the same path on every call.
        val settingsFile = Files.createTempDirectory("opendroid-auto-reply-test")
            .resolve("settings.preferences_pb")
            .toFile()
        return SettingsRepository(
            dataStore = PreferenceDataStoreFactory.create(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                produceFile = { settingsFile }
            ),
            providerCredentialStore = NoCredentials,
            runStartupMigration = false
        )
    }"""
if original.count(old) != 1:
    raise SystemExit("Expected pinned fixture not found exactly once; refusing to patch.")
path.write_text(original.replace(old, new), encoding="utf-8")
print("Prepared test-only stable DataStore path candidate; assertions and timeouts unchanged.")
