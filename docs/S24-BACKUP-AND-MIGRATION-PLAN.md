# AME — Galaxy S24 Backup & Migration Plan (Signing-Cert Mismatch)

**Device:** Galaxy S24 (`RZCX10CZKRZ`, `SM-S921B`, Exynos 2400 `s5e9945`, Android 17 / SDK 37)  
**Package:** `com.zarro.ame` (`versionCode=1`, `versionName=0.1.0`)  
**Historical installed cert SHA-256:** `dc16481fb344e5a9baec3fccb67b781de96dfa4ecde7853bb94edeb4587b4554`  
**Preserved M0 APK cert SHA-256:** `e5533a86424b2a5a52ca667e43154799ad1d4256ef894dc54d44077e164ccddb`  
**Windows user keystore SHA-256:** `b7fc5d141a202370652aee6617ddc2d3fbd6472f6e4599fec1073ca05b972592`

No matching keystore (`dc16481f...`) was found under `E:\A.M.E` or `C:\Users\SUNDAR\.android`.

## 1. Data to Preserve Before Any Uninstall

### External app storage (`/sdcard/Android/data/com.zarro.ame/files/`)
- `models/Gemma4-E2B/gemma-4-E2B-it.litertlm` (`2.3G`) + `manifest.json`
- `models/qwen2.50.5b/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task` (`521M`) + `manifest.json`
- Historical eval/audition folders (`aether2_qual`, `alive_bench`, `alive_pilot`, `aora_eval`, `bloom_hear2_bench`, `chatterbox_bench`, `heartbeat_audition`, `lifelike_audition`, `sonic_eval`, `soul_voice_bench`, `velocity_bench`, `white4_audition`)

### Internal app storage (verified accessible via `run-as com.zarro.ame`)
- `files/speech_models/`: `omnilingual-300m-int8`, `whisper-base-int8`, `whisper-large-v3-turbo-q5`, `whisper-small-int8`, `zipformer-en-streaming`
- `files/voice_models/`: `identities`, `kokoro-int8-multi-lang-v1_0`, `kokoro-litert-lm`, `lexicon-ame-custom.txt`, `omnivoice-gguf`, `vk_cache`
- `files/datastore/`
- `files/evolution/`
- `databases/` (`1.2M`)
- `shared_prefs/` (`28K`)

### Existing APK backup (already completed)
- `e:\A.M.E\.m0-build\s24-installed-check.apk` (`184,434,725` bytes)

## 2. Safe Backup → Verify → Migrate Procedure (Requires Owner Approval for Step 3)

1. **Full backup to PC** (zero risk to S24):
   - Pull `/sdcard/Android/data/com.zarro.ame/files/` to `e:\A.M.E\.m0-build\s24-backup\external_files\`
   - Stream `run-as com.zarro.ame tar -cf - files databases shared_prefs` to `e:\A.M.E\.m0-build\s24-backup\internal_data.tar`
2. **Verify integrity**:
   - Compute SHA-256 of `internal_data.tar`, `gemma-4-E2B-it.litertlm`, and `Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task`.
   - Confirm `tar -tf internal_data.tar` lists all speech/voice models, databases, and datastore files cleanly with zero truncation.
3. **Owner-approved uninstall & install**:
   - `adb uninstall com.zarro.ame`
   - `adb install e:\A.M.E\.m0-build\archive\m0-c1e4c718\app-debug.apk`
4. **Restore models & verify SHA-256**:
   - Push `external_files/models/` back to `/sdcard/Android/data/com.zarro.ame/files/models/`
   - Extract `internal_data.tar` back via `adb exec-in "run-as com.zarro.ame tar -xf -"` (for `speech_models`, `voice_models`, `datastore`, `evolution`, `databases`, `shared_prefs` as appropriate)
   - Grant `RECORD_AUDIO` and `POST_NOTIFICATIONS` and verify app launches cleanly with all models recognized.
