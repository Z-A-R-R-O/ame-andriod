# Downstream Ame C++ Patches over ServeurpersoCom/omnivoice.cpp (MIT, c860954)

These minimal, focused patches accelerate on-device Android Vulkan inference on Samsung Galaxy S24 (Exynos 2400 / Xclipse 940) while preserving upstream numerical behavior and MIT provenance:

1. `ggml/src/ggml-vulkan/CMakeLists.txt`: Points `GGML_VULKAN_USE_PYTHON_SHADER_GEN` to `../../../../third_party/vulkan_shaders_gen.py` inside the project tree so Gradle/NDK builds are hermetic.
2. `ggml/src/ggml-vulkan/ggml-vulkan-types.h` & `ggml-vulkan.cpp`: Adds optional persistent `VkPipelineCache` via `GGML_VK_PIPELINE_CACHE_PATH` (atomic temp+rename write when new compute pipelines compile) to eliminate recurring ~1–2s SPIR-V -> Xclipse ISA JIT stalls across turns and restarts.
3. `src/omnivoice.h`, `src/omnivoice.cpp`, `src/pipeline-codec.h`, `src/pipeline-codec.cpp`:
   - ABI v5 tail fields (`codec_decode_only`, `vk_pipeline_cache_path` on `ov_init_params`; `cfg_schedule_mode` on `ov_tts_params`).
   - `codec_decode_only` mode skips loading unused encoder modules (DAC-Enc, Sem-Enc, HuBERT ~191 MB) when using pre-encoded `.rvq` speaker anchors.
   - Reuses allocated DAC decode `ggml_cgraph` + scheduler buffers when consecutive decodes share the same frame length (`n_frames`).
4. `src/pipeline-tts.h`, `src/pipeline-tts.cpp`, `src/maskgit-tts.h`:
   - Enables `B'=1` conditional-only forward graph execution in `lm_batched_graph_build` and supports `cfg_schedule_mode` (`0=FULL`, `1=EVEN_ODD` cached uncond CFG, `2=FIRST_2`, `3=STEP0_ONLY`).
   - Adds per-step cooperative cancellation polling inside `maskgit_generate` so mid-generation barge-in stops at the very next diffusion step rather than waiting up to `chunk_duration_sec` (15 s).
5. `ggml/src/ggml-vulkan/ggml-vulkan.cpp`: Resolves `vkGetPhysicalDeviceFeatures2` / `vkGetPhysicalDeviceFeatures2KHR` dynamically via `vkGetInstanceProcAddr` so `libame_omnivoice_jni.so` links cleanly against Android NDK API 26 `libvulkan.so` (`minSdk 26`) while still enabling Vulkan 1.1+ features at runtime on API 29+ hardware such as Galaxy S24.
