#!/usr/bin/env python3
"""
Host-side SPIR-V shader generator matching ggml/src/ggml-vulkan/vulkan-shaders/vulkan-shaders-gen.cpp,
invoking the signed Android NDK glslc.exe without requiring an unsigned host C++ compiler binary.
"""
import argparse
import os
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor

TYPE_NAMES = [
    "f32", "f16", "q1_0", "q2_0", "q4_0", "q4_1", "q5_0", "q5_1", "q8_0",
    "q2_k", "q3_k", "q4_k", "q5_k", "q6_k", "iq1_s", "iq1_m", "iq2_xxs",
    "iq2_xs", "iq2_s", "iq3_xxs", "iq3_s", "iq4_xs", "iq4_nl", "mxfp4",
    "nvfp4", "tq1_0", "tq2_0", "bf16", "f8_e4m3",
]

def is_legacy_quant(t): return t in ("q2_0", "q4_0", "q4_1", "q5_0", "q5_1", "q8_0")
def is_k_quant(t): return t.endswith("_k")
def is_iq_quant(t): return t.startswith("iq")
def is_lut_quant(t): return is_iq_quant(t) or t in ("mxfp4", "nvfp4")
def lut_load_vec_a(t): return "8" if t in ("iq1_s", "iq1_m", "iq2_xxs", "iq2_xs", "iq2_s", "iq4_xs") else "4"

def merge_maps(a, b):
    r = dict(a)
    r.update(b)
    return r

def main():
    p = argparse.ArgumentParser()
    p.add_argument("--glslc", default="glslc")
    p.add_argument("--source", default="")
    p.add_argument("--output-dir", default=".")
    p.add_argument("--target-hpp", default="")
    p.add_argument("--target-cpp", default="")
    args, _unknown = p.parse_known_args()

    glslc = args.glslc
    input_filepath = args.source
    output_dir = args.output_dir
    target_hpp = args.target_hpp
    target_cpp = args.target_cpp
    os.makedirs(output_dir, exist_ok=True)
    input_base = os.path.basename(input_filepath) if input_filepath else ""

    shader_entries = []
    compile_tasks = []

    def string_to_spv(name, source, defines, fp16=True, coopmat=False, coopmat2=False, f16acc=False, suffix=""):
        full_name = name + ("_f16acc" if f16acc else "") + ("_cm1" if coopmat else "") + ("_cm2" if coopmat2 else ("" if fp16 else "_fp32")) + suffix
        out_path = os.path.join(output_dir, full_name + ".spv")
        if input_base == "":
            shader_entries.append((full_name, out_path))
            return
        if input_base != source:
            return
        compile_tasks.append((full_name, input_filepath, out_path, dict(defines), coopmat))

    def matmul_shaders(fp16, matmul_id_type, coopmat, coopmat2, f16acc, dot2=False):
        load_vec = "1" if coopmat2 else ("8" if fp16 else "4")
        aligned_b_type_f32 = "float" if coopmat2 else ("mat2x4" if fp16 else "vec4")
        aligned_b_type_f16 = "float16_t" if coopmat2 else ("f16mat2x4" if fp16 else "f16vec4")
        dot2_sfx = "_dot2" if dot2 else ""

        base_dict = {}
        shader_name = "matmul"
        if matmul_id_type == "DEFAULT":
            base_dict["MUL_MAT_ID"] = "1"
            shader_name = "matmul_id"
        elif matmul_id_type == "SUBGROUP":
            base_dict["MUL_MAT_ID"] = "1"
            base_dict["MUL_MAT_ID_USE_SUBGROUPS"] = "1"
            shader_name = "matmul_id_subgroup"
        if fp16:
            base_dict["FLOAT16"] = "1"
        base_dict["ACC_TYPE"] = "float16_t" if f16acc else "float"
        base_dict["ACC_TYPEV2"] = "f16vec2" if f16acc else "vec2"
        base_dict["ACC_TYPE_VEC4"] = "f16vec4" if f16acc else "vec4"
        if f16acc:
            base_dict["ACC_TYPE_MAX"] = "float16_t(65504.0)"
            base_dict["ACC_F16"] = "1"
        if coopmat:
            base_dict["COOPMAT"] = "1"
        if dot2:
            base_dict["DOT2_F16"] = "1"
        source_name = "mul_mm_cm2.comp" if coopmat2 else "mul_mm.comp"

        def float_type(vec, t):
            if vec == 1:
                if t == "bf16":
                    return "bfloat16_t" if (coopmat or coopmat2) else "float"
                return "float16_t" if (coopmat2 or fp16) else "float"
            if vec == 2:
                if t == "bf16":
                    return "bf16vec2" if (coopmat or coopmat2) else "vec2"
                return "f16vec2" if (coopmat2 or fp16) else "vec2"
            if vec == 4:
                if t == "bf16":
                    return "bf16vec4" if (coopmat or coopmat2) else "vec4"
                return "f16vec4" if (coopmat2 or fp16) else "vec4"
            if vec == 8:
                if t == "bf16":
                    return "mat2x4"
                return "f16mat2x4" if (coopmat2 or fp16) else "mat2x4"
            raise ValueError(vec)

        ft_f16 = {"FLOAT_TYPE": float_type(1, "f16"), "FLOAT_TYPEV2": float_type(2, "f16"),
                  "FLOAT_TYPEV4": float_type(4, "f16"), "FLOAT_TYPEV8": float_type(8, "f16")}
        string_to_spv(shader_name + "_f32_f16" + dot2_sfx, source_name, merge_maps(base_dict, {**ft_f16, "DATA_A_F32": "1", "LOAD_VEC_A": load_vec, "LOAD_VEC_B": load_vec, "B_TYPE": aligned_b_type_f16, "B_TYPE_SCALAR": "float16_t", "B_TYPEV4": "f16vec4", "D_TYPE": "float"}), fp16, coopmat, coopmat2, f16acc)
        string_to_spv(shader_name + "_f16" + dot2_sfx, source_name, merge_maps(base_dict, {**ft_f16, "DATA_A_F16": "1", "LOAD_VEC_A": load_vec, "LOAD_VEC_B": load_vec, "B_TYPE": aligned_b_type_f16, "B_TYPE_SCALAR": "float16_t", "B_TYPEV4": "f16vec4", "D_TYPE": "float"}), fp16, coopmat, coopmat2, f16acc)

        load_vec_a = "1" if coopmat2 else "4"
        to_float_type = "uintBitsToBFloat16EXT" if (coopmat or coopmat2) else "bf16_to_fp32"
        ft_bf16 = {"FLOAT_TYPE": float_type(1, "bf16"), "FLOAT_TYPEV2": float_type(2, "bf16"), "FLOAT_TYPEV4": float_type(4, "bf16")}
        if not (coopmat or coopmat2) and not dot2:
            string_to_spv(shader_name + "_bf16", source_name, merge_maps(base_dict, {**ft_bf16, "TO_FLOAT_TYPE": to_float_type, "DATA_A_BF16": "1", "LOAD_VEC_A": load_vec_a, "LOAD_VEC_B": "4", "B_TYPE": "bfloat16_t" if coopmat2 else "u16vec4", "B_TYPE_SCALAR": "bfloat16_t" if coopmat2 else "uint16_t", "B_TYPEV4": "bf16vec4", "D_TYPE": "float", "B_IS_FLOAT": "1", "DATA_B_BF16": "1"}), fp16, coopmat, coopmat2, f16acc)

        for tname in TYPE_NAMES:
            if tname == "bf16":
                continue
            data_a_key = "DATA_A_" + tname.upper()
            ft = {"FLOAT_TYPE": float_type(1, tname), "FLOAT_TYPEV2": float_type(2, tname),
                  "FLOAT_TYPEV4": float_type(4, tname), "FLOAT_TYPEV8": float_type(8, tname)}
            if tname in ("f32", "f16"):
                if not coopmat2:
                    string_to_spv(shader_name + "_" + tname + "_f32" + dot2_sfx, source_name, merge_maps(base_dict, {**ft, data_a_key: "1", "LOAD_VEC_A": load_vec, "LOAD_VEC_B": load_vec, "B_TYPE": aligned_b_type_f32, "B_TYPE_SCALAR": "float", "B_TYPEV4": "vec4", "D_TYPE": "float"}), fp16, coopmat, coopmat2, f16acc)
                continue
            if tname == "f8_e4m3":
                lva = "1" if coopmat2 else "4"
                if not coopmat2:
                    string_to_spv(shader_name + "_f8_e4m3_f32" + dot2_sfx, source_name, merge_maps(base_dict, {**ft, data_a_key: "1", "LOAD_VEC_A": lva, "LOAD_VEC_B": load_vec, "B_TYPE": aligned_b_type_f32, "B_TYPE_SCALAR": "float", "B_TYPEV4": "vec4", "D_TYPE": "float"}), fp16, coopmat, coopmat2, f16acc)
                string_to_spv(shader_name + "_f8_e4m3_f16" + dot2_sfx, source_name, merge_maps(base_dict, {**ft, data_a_key: "1", "LOAD_VEC_A": lva, "LOAD_VEC_B": load_vec, "B_TYPE": aligned_b_type_f16, "B_TYPE_SCALAR": "float16_t", "B_TYPEV4": "f16vec4", "D_TYPE": "float"}), fp16, coopmat, coopmat2, f16acc)
                continue
            if is_lut_quant(tname):
                lva = lut_load_vec_a(tname)
                string_to_spv(shader_name + "_" + tname + "_f16" + dot2_sfx, source_name, merge_maps(base_dict, {**ft, data_a_key: "1", "LOAD_VEC_A": lva, "LOAD_VEC_B": load_vec, "B_TYPE": aligned_b_type_f16, "B_TYPE_SCALAR": "float16_t", "B_TYPEV4": "f16vec4", "D_TYPE": "float"}), fp16, coopmat, coopmat2, f16acc)
                if not coopmat2:
                    string_to_spv(shader_name + "_" + tname + "_f32" + dot2_sfx, source_name, merge_maps(base_dict, {**ft, data_a_key: "1", "LOAD_VEC_A": lva, "LOAD_VEC_B": load_vec, "B_TYPE": aligned_b_type_f32, "B_TYPE_SCALAR": "float", "B_TYPEV4": "vec4", "D_TYPE": "float"}), fp16, coopmat, coopmat2, f16acc)
                continue

        qft = {"FLOAT_TYPE": float_type(1, "q4_0"), "FLOAT_TYPEV2": float_type(2, "q4_0"),
               "FLOAT_TYPEV4": float_type(4, "q4_0"), "FLOAT_TYPEV8": float_type(8, "q4_0")}
        string_to_spv(shader_name + "_quant_f16" + dot2_sfx, source_name, merge_maps(base_dict, {**qft, "MULMAT_QUANT": "1", "LOAD_VEC_B": load_vec, "B_TYPE": aligned_b_type_f16, "B_TYPE_SCALAR": "float16_t", "B_TYPEV4": "f16vec4", "D_TYPE": "float"}), fp16, coopmat, coopmat2, f16acc)
        if not coopmat2:
            string_to_spv(shader_name + "_quant_f32" + dot2_sfx, source_name, merge_maps(base_dict, {**qft, "MULMAT_QUANT": "1", "LOAD_VEC_B": load_vec, "B_TYPE": aligned_b_type_f32, "B_TYPE_SCALAR": "float", "B_TYPEV4": "vec4", "D_TYPE": "float"}), fp16, coopmat, coopmat2, f16acc)

    for matmul_id_type in ("NONE", "DEFAULT", "SUBGROUP"):
        matmul_shaders(False, matmul_id_type, False, False, False)
        matmul_shaders(True, matmul_id_type, False, False, False)
        matmul_shaders(True, matmul_id_type, False, False, True)
        matmul_shaders(True, matmul_id_type, False, False, False, True)
        matmul_shaders(True, matmul_id_type, False, False, True, True)

    for fp16 in (False, True):
        if fp16:
            base_dict = {"FLOAT_TYPE": "float16_t", "FLOAT_TYPEV2": "f16vec2", "FLOAT_TYPEV4": "f16vec4", "FLOAT16": "1", "FLOAT_TYPE_MAX": "float16_t(65504.0)"}
        else:
            base_dict = {"FLOAT_TYPE": "float", "FLOAT_TYPEV2": "vec2", "FLOAT_TYPEV4": "vec4"}
        for f16acc in (False, True):
            fa_base = dict(base_dict)
            fa_base["ACC_TYPE"] = "float16_t" if (fp16 and f16acc) else "float"
            fa_base["ACC_TYPEV2"] = "f16vec2" if (fp16 and f16acc) else "vec2"
            fa_base["ACC_TYPEV4"] = "f16vec4" if (fp16 and f16acc) else "vec4"
            fa_base["DATA_A_IQ4_NL"] = "1"
            if fp16 and f16acc:
                fa_base["ACC_TYPE_MAX"] = "float16_t(65504.0)"
            string_to_spv("flash_attn_f32_f16", "flash_attn.comp", merge_maps(fa_base, {"Q_TYPE": "float", "D_TYPE": "float", "D_TYPEV4": "vec4"}), fp16, False, False, f16acc)
            if fp16:
                string_to_spv("flash_attn_f32_f16_dot2", "flash_attn.comp", merge_maps(fa_base, {"Q_TYPE": "float", "D_TYPE": "float", "D_TYPEV4": "vec4", "DOT2_F16": "1"}), fp16, False, False, f16acc)

    base_dict = {"FLOAT_TYPE": "float", "FLOAT_TYPEV2": "vec2"}
    for tname in TYPE_NAMES:
        data_a_key = "DATA_A_" + tname.upper()
        shader = ("mul_mat_vec_" + tname + ".comp") if (tname.endswith("_k") or tname.startswith(("iq1_", "iq2_", "iq3_")) or tname in ("iq4_xs", "tq2_0", "tq1_0")) else "mul_mat_vec.comp"
        string_to_spv("mul_mat_vec_" + tname + "_f32_f32", shader, merge_maps(base_dict, {data_a_key: "1", "B_TYPE": "float", "B_TYPEV2": "vec2", "B_TYPEV4": "vec4", "D_TYPE": "float"}))
        string_to_spv("mul_mat_vec_" + tname + "_f16_f32", shader, merge_maps(base_dict, {data_a_key: "1", "B_TYPE": "float16_t", "B_TYPEV2": "f16vec2", "B_TYPEV4": "f16vec4", "D_TYPE": "float"}))
        string_to_spv("mul_mat_vec_" + tname + "_f32_f32_subgroup", shader, merge_maps(base_dict, {data_a_key: "1", "B_TYPE": "float", "B_TYPEV2": "vec2", "B_TYPEV4": "vec4", "D_TYPE": "float", "USE_SUBGROUP_ADD": "1"}))
        string_to_spv("mul_mat_vec_" + tname + "_f16_f32_subgroup", shader, merge_maps(base_dict, {data_a_key: "1", "B_TYPE": "float16_t", "B_TYPEV2": "f16vec2", "B_TYPEV4": "f16vec4", "D_TYPE": "float", "USE_SUBGROUP_ADD": "1"}))
        string_to_spv("mul_mat_vec_" + tname + "_f32_f32_subgroup_no_shmem", shader, merge_maps(base_dict, {data_a_key: "1", "B_TYPE": "float", "B_TYPEV2": "vec2", "B_TYPEV4": "vec4", "D_TYPE": "float", "USE_SUBGROUP_ADD_NO_SHMEM": "1"}))
        string_to_spv("mul_mat_vec_" + tname + "_f16_f32_subgroup_no_shmem", shader, merge_maps(base_dict, {data_a_key: "1", "B_TYPE": "float16_t", "B_TYPEV2": "f16vec2", "B_TYPEV4": "f16vec4", "D_TYPE": "float", "USE_SUBGROUP_ADD_NO_SHMEM": "1"}))
        string_to_spv("mul_mat_vec_id_" + tname + "_f32_f32", shader, merge_maps(base_dict, {"MUL_MAT_ID": "1", data_a_key: "1", "B_TYPE": "float", "B_TYPEV2": "vec2", "B_TYPEV4": "vec4", "D_TYPE": "float"}))
        string_to_spv("mul_mat_vec_id_" + tname + "_f32_f32_subgroup", shader, merge_maps(base_dict, {"MUL_MAT_ID": "1", data_a_key: "1", "B_TYPE": "float", "B_TYPEV2": "vec2", "B_TYPEV4": "vec4", "D_TYPE": "float", "USE_SUBGROUP_ADD": "1"}))
        string_to_spv("mul_mat_vec_id_" + tname + "_f32_f32_subgroup_no_shmem", shader, merge_maps(base_dict, {"MUL_MAT_ID": "1", data_a_key: "1", "B_TYPE": "float", "B_TYPEV2": "vec2", "B_TYPEV4": "vec4", "D_TYPE": "float", "USE_SUBGROUP_ADD_NO_SHMEM": "1"}))

        if tname not in ("f16", "bf16"):
            string_to_spv("dequant_" + tname, "dequant_" + tname + ".comp", merge_maps(base_dict, {data_a_key: "1", "D_TYPE": "float16_t"}))
        if tname == "q8_0":
            string_to_spv("dequant_" + tname + "_transpose", "dequant_" + tname + ".comp", merge_maps(base_dict, {data_a_key: "1", "D_TYPE": "float16_t", "DEQUANT_TRANSPOSE": "1"}))

        gshader = "get_rows.comp" if tname in ("f32", "f16", "bf16", "f8_e4m3") else "get_rows_quant.comp"
        if tname == "f16":
            string_to_spv("get_rows_" + tname, gshader, merge_maps(base_dict, {"TEMP_TYPE": "FLOAT_TYPE", data_a_key: "1", "B_TYPE": "int", "D_TYPE": "float16_t", "OPTIMIZATION_ERROR_WORKAROUND": "1"}))
        else:
            string_to_spv("get_rows_" + tname, gshader, merge_maps(base_dict, {"TEMP_TYPE": "FLOAT_TYPE", data_a_key: "1", "B_TYPE": "int", "D_TYPE": "float16_t"}))
        string_to_spv("get_rows_" + tname + "_f32", gshader, merge_maps(base_dict, {"TEMP_TYPE": "FLOAT_TYPE", data_a_key: "1", "B_TYPE": "int", "D_TYPE": "float"}))

    string_to_spv("get_rows_i32", "get_rows.comp", {"TEMP_TYPE": "uint", "A_TYPE": "uint", "B_TYPE": "int", "D_TYPE": "uint"})
    string_to_spv("mul_mat_vec_p021_f16_f32_subgroup_add", "mul_mat_vec_p021.comp", {"A_TYPE": "float16_t", "A_TYPEV4": "f16vec4", "B_TYPE": "float", "B_TYPEV4": "vec4", "D_TYPE": "float", "USE_SUBGROUP_ADD": "1"})
    string_to_spv("mul_mat_vec_p021_f16_f32", "mul_mat_vec_p021.comp", {"A_TYPE": "float16_t", "A_TYPEV4": "f16vec4", "B_TYPE": "float", "B_TYPEV4": "vec4", "D_TYPE": "float"})
    string_to_spv("mul_mat_vec_nc_f16_f32", "mul_mat_vec_nc.comp", {"A_TYPE": "float16_t", "A_TYPEV4": "f16vec4", "B_TYPE": "float", "B_TYPEV4": "vec4", "D_TYPE": "float"})
    string_to_spv("norm_f32", "norm.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"}))
    string_to_spv("group_norm_f32", "group_norm.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"}))
    for use_sub in (False, True):
        sfx = "_subgroup" if use_sub else ""
        rms_dict = merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "C_TYPE": "float", "D_TYPE": "float", "USE_SUBGROUP_ADD": "1" if use_sub else "0"})
        rms_bf16 = merge_maps(base_dict, {"A_TYPE": "uint16_t", "B_TYPE": "float", "C_TYPE": "float", "D_TYPE": "uint16_t", "DATA_A_BF16": "1", "DATA_D_BF16": "1", "USE_SUBGROUP_ADD": "1" if use_sub else "0"})
        string_to_spv("rms_norm_f32" + sfx, "rms_norm.comp", rms_dict)
        string_to_spv("rms_norm_bf16" + sfx, "rms_norm.comp", rms_bf16)
        string_to_spv("rms_norm_mul_add_f32" + sfx, "rms_norm.comp", merge_maps(rms_dict, {"RMS_NORM_ADD_FUSION": "1"}))
        string_to_spv("rms_norm_mul_add_bf16_f32" + sfx, "rms_norm.comp", merge_maps(rms_bf16, {"RMS_NORM_ADD_FUSION": "1"}))
        string_to_spv("rms_norm_mul_add_bf16_bf16" + sfx, "rms_norm.comp", merge_maps({"C_TYPE": "uint16_t", "DATA_C_BF16": "1", "RMS_NORM_ADD_FUSION": "1"}, rms_bf16))
        string_to_spv("rms_norm_set_rows_f32_f32" + sfx, "rms_norm.comp", merge_maps(rms_dict, {"RMS_NORM_SET_ROWS_FUSION": "1"}))
        string_to_spv("rms_norm_set_rows_f32_f16" + sfx, "rms_norm.comp", merge_maps({"D_TYPE": "float16_t", "RMS_NORM_SET_ROWS_FUSION": "1"}, rms_dict))
        string_to_spv("rms_norm_mul_rope_f32_f32" + sfx, "rms_norm.comp", merge_maps(rms_dict, {"ROPE_D_TYPE": "float", "RMS_NORM_ROPE_FUSION": "1"}))
        string_to_spv("rms_norm_mul_rope_f32_f16" + sfx, "rms_norm.comp", merge_maps(rms_dict, {"ROPE_D_TYPE": "float16_t", "RMS_NORM_ROPE_FUSION": "1"}))
    string_to_spv("rms_norm_mul_add_partials_f32", "rms_norm_partials.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "RMS_NORM_ADD_FUSION": "1"}))
    string_to_spv("rms_norm_partials_f32", "rms_norm_partials.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"}))
    string_to_spv("rms_norm_back_f32", "rms_norm_back.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"}))
    string_to_spv("l2_norm_f32", "l2_norm.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"}))

    for name, src_f, defs in [
        ("cpy_32", "copy.comp", {"A_TYPE": "uint", "D_TYPE": "uint"}),
        ("cpy_f32_f16", "copy.comp", {"A_TYPE": "float", "D_TYPE": "float16_t"}),
        ("cpy_16", "copy.comp", {"A_TYPE": "uint16_t", "D_TYPE": "uint16_t"}),
        ("cpy_f16_f32", "copy.comp", {"A_TYPE": "float16_t", "D_TYPE": "float", "OPTIMIZATION_ERROR_WORKAROUND": "1"}),
        ("cpy_f32_bf16", "copy.comp", {"A_TYPE": "float", "D_TYPE": "uint16_t", "DATA_D_BF16": "1"}),
        ("cpy_bf16_f32", "copy.comp", {"A_TYPE": "uint16_t", "D_TYPE": "float", "DATA_A_BF16": "1"}),
        ("cpy_bf16_f16", "copy.comp", {"A_TYPE": "uint16_t", "D_TYPE": "float16_t", "DATA_A_BF16": "1"}),
        ("cpy_8", "copy.comp", {"A_TYPE": "uint8_t", "D_TYPE": "uint8_t"}),
        ("cpy_f8_e4m3_f16", "copy.comp", {"A_TYPE": "uint8_t", "D_TYPE": "float16_t", "DATA_A_F8_E4M3": "1"}),
        ("contig_cpy_32", "contig_copy.comp", {"A_TYPE": "uint", "D_TYPE": "uint"}),
        ("contig_cpy_f32_i32", "contig_copy.comp", {"A_TYPE": "float", "D_TYPE": "int"}),
        ("contig_cpy_i32_f32", "contig_copy.comp", {"A_TYPE": "int", "D_TYPE": "float"}),
        ("contig_cpy_f32_f16", "contig_copy.comp", {"A_TYPE": "float", "D_TYPE": "float16_t"}),
        ("contig_cpy_16", "contig_copy.comp", {"A_TYPE": "uint16_t", "D_TYPE": "uint16_t"}),
        ("contig_cpy_f16_f32", "contig_copy.comp", {"A_TYPE": "float16_t", "D_TYPE": "float", "OPTIMIZATION_ERROR_WORKAROUND": "1"}),
        ("contig_cpy_f32_bf16", "contig_copy.comp", {"A_TYPE": "float", "D_TYPE": "uint16_t", "DATA_D_BF16": "1"}),
        ("contig_cpy_bf16_f32", "contig_copy.comp", {"A_TYPE": "uint16_t", "D_TYPE": "float", "DATA_A_BF16": "1"}),
        ("contig_cpy_bf16_f16", "contig_copy.comp", {"A_TYPE": "uint16_t", "D_TYPE": "float16_t", "DATA_A_BF16": "1"}),
        ("contig_cpy_8", "contig_copy.comp", {"A_TYPE": "uint8_t", "D_TYPE": "uint8_t"}),
        ("contig_cpy_f8_e4m3_f16", "contig_copy.comp", {"A_TYPE": "uint8_t", "D_TYPE": "float16_t", "DATA_A_F8_E4M3": "1"}),
        ("cpy_f32_i32", "copy.comp", {"A_TYPE": "float", "D_TYPE": "int"}),
        ("cpy_i32_f32", "copy.comp", {"A_TYPE": "int", "D_TYPE": "float"}),
        ("cpy_transpose_16", "copy_transpose.comp", {"A_TYPE": "uint16_t", "D_TYPE": "uint16_t", "SH_TYPE": "uint"}),
        ("cpy_transpose_32", "copy_transpose.comp", {"A_TYPE": "uint", "D_TYPE": "uint", "SH_TYPE": "uint"}),
        ("cpy_transpose_f32_f16", "copy_transpose.comp", {"A_TYPE": "float", "D_TYPE": "float16_t", "SH_TYPE": "float"}),
        ("cpy_transpose_02_16", "copy_transpose_02.comp", {"A_TYPE": "uint16_t", "D_TYPE": "uint16_t"}),
        ("cpy_transpose_02_32", "copy_transpose_02.comp", {"A_TYPE": "uint", "D_TYPE": "uint"}),
    ]:
        string_to_spv(name, src_f, defs)

    for t in ("q1_0", "q2_0", "q4_0", "q4_1", "q5_0", "q5_1", "q8_0", "iq4_nl"):
        string_to_spv("cpy_f32_" + t, "copy_to_quant.comp", {"DATA_A_" + t.upper(): "1", "S_TYPE": "float", "D_TYPE": "float", "FLOAT_TYPE": "float"})
        string_to_spv("cpy_" + t + "_f32", "copy_from_quant.comp", {"DATA_A_" + t.upper(): "1", "D_TYPE": "float", "FLOAT_TYPE": "float"})

    for sf, st in (("f32", "float"), ("f16", "float16_t")):
        for dst in ("f32", "f16", "bf16", "q1_0", "q2_0", "q4_0", "q4_1", "q5_0", "q5_1", "q8_0", "iq4_nl"):
            string_to_spv(f"set_rows_{sf}_{dst}_i32", "copy_to_quant.comp", {"SET_ROWS": "1", "DATA_A_" + dst.upper(): "1", "B_TYPE": "uint", "B_SIZE": "32", "S_TYPE": st, "D_TYPE": "float", "FLOAT_TYPE": "float"})
            string_to_spv(f"set_rows_{sf}_{dst}_i64", "copy_to_quant.comp", {"SET_ROWS": "1", "DATA_A_" + dst.upper(): "1", "B_TYPE": "uvec2", "B_SIZE": "64", "S_TYPE": st, "D_TYPE": "float", "FLOAT_TYPE": "float"})

    for op in ("add", "sub", "mul", "div", "add_rms"):
        for s0 in (False, True):
            for s1 in (False, True):
                for df in (False, True):
                    source = "add" if op == "add_rms" else op
                    name = op + ("_f16" if s0 else "_f32") + ("_f16" if s1 else "_f32") + ("_f16" if df else "_f32")
                    string_to_spv(name, source + ".comp", {"A_TYPE": "float16_t" if s0 else "float", "B_TYPE": "float16_t" if s1 else "float", "D_TYPE": "float16_t" if df else "float", "FLOAT_TYPE": "float", "ADD_RMS": "1" if op == "add_rms" else "0"})
    for op in ("add", "sub", "mul", "div"):
        string_to_spv(op + "_bf16_f32_bf16", op + ".comp", {"A_TYPE": "uint16_t", "B_TYPE": "float", "D_TYPE": "uint16_t", "DATA_A_BF16": "1", "DATA_D_BF16": "1", "FLOAT_TYPE": "float", "ADD_RMS": "0"})
        string_to_spv(op + "_bf16_bf16_bf16", op + ".comp", {"A_TYPE": "uint16_t", "B_TYPE": "uint16_t", "D_TYPE": "uint16_t", "DATA_A_BF16": "1", "DATA_B_BF16": "1", "DATA_D_BF16": "1", "FLOAT_TYPE": "float", "ADD_RMS": "0"})

    string_to_spv("sub_f32", "sub.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "FLOAT_TYPE": "float"})
    string_to_spv("acc_f32", "acc.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "FLOAT_TYPE": "float"})
    string_to_spv("split_k_reduce", "mul_mat_split_k_reduce.comp", {})
    string_to_spv("stream_k_fixup", "mul_mat_stream_k_fixup.comp", {})
    string_to_spv("fa_split_k_reduce", "flash_attn_split_k_reduce.comp", {})
    string_to_spv("fa_mask_opt", "flash_attn_mask_opt.comp", {})
    string_to_spv("fa_sparse_compact", "flash_attn_sparse_compact.comp", {})
    string_to_spv("fa_sparse_compact_subgroup", "flash_attn_sparse_compact.comp", {"USE_SUBGROUPS": "1"})
    string_to_spv("fa_kv_rows_copy", "flash_attn_kv_rows_copy.comp", {})
    string_to_spv("quantize_q8_1", "quantize_q8_1.comp", {})
    string_to_spv("quantize_q8_1_subgroup", "quantize_q8_1.comp", {"USE_SUBGROUPS": "1"})
    string_to_spv("quantize_q8_1_x4", "quantize_q8_1.comp", {"QBLOCK_X4": "1"})
    string_to_spv("quantize_q8_1_x4_subgroup", "quantize_q8_1.comp", {"QBLOCK_X4": "1", "USE_SUBGROUPS": "1"})
    string_to_spv("mul_f32", "mul.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "FLOAT_TYPE": "float"})
    string_to_spv("div_f32", "div.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "FLOAT_TYPE": "float"})
    string_to_spv("repeat_i32", "repeat.comp", {"A_TYPE": "int32_t", "D_TYPE": "int32_t"})
    string_to_spv("repeat_back_f32", "repeat_back.comp", {"A_TYPE": "float", "D_TYPE": "float"})
    string_to_spv("get_rows_back_f32", "get_rows_back.comp", {"A_TYPE": "float", "B_TYPE": "int", "D_TYPE": "float"})
    string_to_spv("repeat_i16", "repeat.comp", {"A_TYPE": "int16_t", "D_TYPE": "int16_t"})
    string_to_spv("mul_mat_scale_f32", "mul_mat_scale.comp", {})
    string_to_spv("pad_f32", "pad.comp", {"A_TYPE": "float", "D_TYPE": "float"})
    string_to_spv("pad_reflect_1d_f32", "pad_reflect_1d.comp", {"A_TYPE": "float", "D_TYPE": "float"})
    for sfx, t in (("i8", "uint8_t"), ("i16", "uint16_t"), ("i32", "uint"), ("i64", "uvec2")):
        string_to_spv("concat_" + sfx, "concat.comp", {"A_TYPE": t, "B_TYPE": t, "D_TYPE": t})
    for sfx, t in (("i8", "uint8_t"), ("i16", "uint16_t"), ("i32", "uint")):
        string_to_spv("concat_transpose_" + sfx, "concat_transpose.comp", {"A_TYPE": t, "B_TYPE": t, "D_TYPE": t})
    string_to_spv("upscale_f32", "upscale.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})

    for t, td in (("f32", {"A_TYPE": "float", "D_TYPE": "float"}), ("f16", {"A_TYPE": "float16_t", "D_TYPE": "float16_t"}), ("bf16", {"A_TYPE": "uint16_t", "D_TYPE": "uint16_t", "DATA_A_BF16": "1", "DATA_D_BF16": "1"})):
        for op in ("exp", "expm1", "gelu", "gelu_erf", "gelu_quick", "silu", "relu", "sqr", "sqrt", "sin",
                   "cos", "clamp", "leaky_relu", "neg", "tanh", "sigmoid", "hardsigmoid", "hardswish", "abs",
                   "elu", "xielu", "sgn", "softplus", "step", "round", "ceil", "floor", "trunc"):
            string_to_spv(op + "_" + t, "unary.comp", merge_maps(td, {"OP": "op_" + op}))
        for op in ("geglu", "reglu", "swiglu", "swiglu_oai", "swiglu_clamp", "geglu_erf", "geglu_quick"):
            string_to_spv(op + "_" + t, op + ".comp", td)
        string_to_spv("log_" + t, "log.comp", td)
        string_to_spv("scale_" + t, "scale.comp", merge_maps(td, {"FLOAT_TYPE": "float"}))
        mul_d = merge_maps(td, {"B_TYPE": td["A_TYPE"], "FLOAT_TYPE": "float", "UNARY_MUL_FUSION": "1"})
        if t == "bf16":
            mul_d["DATA_B_BF16"] = "1"
        for op in ("gelu", "sigmoid", "silu", "softplus"):
            string_to_spv(op + "_mul_" + t, "unary.comp", merge_maps(mul_d, {"OP": "op_" + op}))

    for n, s, d in [
        ("tri_16", "tri.comp", {"A_TYPE": "uint16_t", "D_TYPE": "uint16_t"}),
        ("tri_32", "tri.comp", {"A_TYPE": "uint", "D_TYPE": "uint"}),
        ("diag_16", "diag.comp", {"A_TYPE": "uint16_t", "D_TYPE": "uint16_t"}),
        ("diag_32", "diag.comp", {"A_TYPE": "uint", "D_TYPE": "uint"}),
        ("add1_f16_f16", "add1.comp", {"A_TYPE": "float16_t", "B_TYPE": "float16_t", "D_TYPE": "float16_t", "FLOAT_TYPE": "float"}),
        ("add1_f16_f32", "add1.comp", {"A_TYPE": "float16_t", "B_TYPE": "float", "D_TYPE": "float16_t", "FLOAT_TYPE": "float"}),
        ("add1_f32_f32", "add1.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "FLOAT_TYPE": "float"}),
        ("arange_f32", "arange.comp", {"A_TYPE": "float", "D_TYPE": "float", "FLOAT_TYPE": "float"}),
        ("fill_f32", "fill.comp", {"D_TYPE": "float", "FLOAT_TYPE": "float"}),
        ("fill_f16", "fill.comp", {"D_TYPE": "float16_t", "FLOAT_TYPE": "float"}),
        ("sleep", "sleep.comp", {}),
        ("silu_back_f32", "silu_back.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"}),
        ("soft_max_f32", "soft_max.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("soft_max_f32_f16", "soft_max.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float16_t", "D_TYPE": "float"})),
        ("soft_max_short_f32", "soft_max_short.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("soft_max_short_f32_f16", "soft_max_short.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float16_t", "D_TYPE": "float"})),
        ("soft_max_back_f32", "soft_max_back.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("soft_max_large1_f32", "soft_max_large1.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("soft_max_large2_f32", "soft_max_large2.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("soft_max_large3_f32", "soft_max_large3.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("soft_max_large1_f32_f16", "soft_max_large1.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float16_t", "D_TYPE": "float"})),
        ("soft_max_large2_f32_f16", "soft_max_large2.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float16_t", "D_TYPE": "float"})),
        ("soft_max_large3_f32_f16", "soft_max_large3.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float16_t", "D_TYPE": "float"})),
        ("rope_norm_f32", "rope_norm.comp", {"A_TYPE": "float", "ROPE_D_TYPE": "float"}),
        ("rope_norm_f16", "rope_norm.comp", {"A_TYPE": "float16_t", "ROPE_D_TYPE": "float16_t"}),
        ("rope_norm_f32_f16", "rope_norm.comp", {"A_TYPE": "float", "ROPE_D_TYPE": "float16_t"}),
        ("rope_neox_f32", "rope_neox.comp", {"A_TYPE": "float", "ROPE_D_TYPE": "float"}),
        ("rope_neox_f16", "rope_neox.comp", {"A_TYPE": "float16_t", "ROPE_D_TYPE": "float16_t"}),
        ("rope_neox_f32_f16", "rope_neox.comp", {"A_TYPE": "float", "ROPE_D_TYPE": "float16_t"}),
        ("rope_multi_f32", "rope_multi.comp", {"A_TYPE": "float", "ROPE_D_TYPE": "float"}),
        ("rope_multi_f16", "rope_multi.comp", {"A_TYPE": "float16_t", "ROPE_D_TYPE": "float16_t"}),
        ("rope_multi_f32_f16", "rope_multi.comp", {"A_TYPE": "float", "ROPE_D_TYPE": "float16_t"}),
        ("rope_vision_f32", "rope_vision.comp", {"A_TYPE": "float", "ROPE_D_TYPE": "float"}),
        ("rope_vision_f16", "rope_vision.comp", {"A_TYPE": "float16_t", "ROPE_D_TYPE": "float16_t"}),
        ("argsort_f32", "argsort.comp", {"A_TYPE": "float"}),
        ("argsort_large_f32", "argsort_large.comp", {"A_TYPE": "float"}),
        ("topk_argsort_f32", "topk_argsort.comp", {"A_TYPE": "float"}),
        ("topk_nary_search_f32", "topk_nary_search.comp", {"A_TYPE": "float"}),
        ("topk_radix_select_f32", "topk_radix_select.comp", {"A_TYPE": "float"}),
        ("topk_radix_select_f32_subgroup", "topk_radix_select.comp", {"A_TYPE": "float", "USE_SUBGROUPS": "1"}),
        ("argmax_f32", "argmax.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "int"})),
        ("sum_rows_f32", "sum_rows.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"})),
        ("sum_rows_short_f32", "sum_rows_short.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"})),
        ("cross_entropy_loss_f32", "cross_entropy_loss.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("cross_entropy_loss_back_f32", "cross_entropy_loss_back.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("fwht_f32", "fwht.comp", {"A_TYPE": "float"}),
        ("fwht_shmem_f32", "fwht.comp", {"A_TYPE": "float", "FWHT_SHMEM": "1"}),
        ("fwht_f16", "fwht.comp", {"A_TYPE": "float16_t"}),
        ("fwht_shmem_f16", "fwht.comp", {"A_TYPE": "float16_t", "FWHT_SHMEM": "1"}),
        ("count_equal_i32", "count_equal.comp", merge_maps(base_dict, {"A_TYPE": "int", "B_TYPE": "int", "D_TYPE": "int"})),
        ("dsv4_hc_comb_f32", "dsv4_hc_comb.comp", {}),
        ("dsv4_hc_pre_f32", "dsv4_hc_pre.comp", {}),
        ("dsv4_hc_post_f32", "dsv4_hc_post.comp", {}),
        ("top_k_mask_f16", "top_k_mask.comp", {"MASK_TYPE": "uint16_t"}),
        ("top_k_mask_f32", "top_k_mask.comp", {"MASK_TYPE": "uint"}),
        ("cumsum_f32", "cumsum.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"})),
        ("cumsum_multipass1_f32", "cumsum_multipass1.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"})),
        ("cumsum_multipass2_f32", "cumsum_multipass2.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"})),
        ("count_experts", "count_experts.comp", merge_maps(base_dict, {"A_TYPE": "uint", "D_TYPE": "uint"})),
        ("count_experts_subgroup", "count_experts.comp", merge_maps(base_dict, {"A_TYPE": "uint", "D_TYPE": "uint", "USE_SUBGROUPS": "1"})),
        ("out_prod_f32", "out_prod.comp", {}),
        ("timestep_embedding_f32", "timestep_embedding.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"})),
        ("conv_transpose_1d_f32", "conv_transpose_1d.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"}),
        ("col2im_1d_f32", "col2im_1d.comp", {"DATA_A_F32": "1", "A_TYPE": "float", "D_TYPE": "float"}),
        ("col2im_1d_f16", "col2im_1d.comp", {"DATA_A_F16": "1", "A_TYPE": "float16_t", "D_TYPE": "float16_t"}),
        ("col2im_1d_bf16", "col2im_1d.comp", {"DATA_A_BF16": "1", "A_TYPE": "uint16_t", "D_TYPE": "uint16_t"}),
        ("snake_f32", "snake.comp", {"DATA_A_F32": "1", "A_TYPE": "float", "D_TYPE": "float"}),
        ("snake_f16", "snake.comp", {"DATA_A_F16": "1", "A_TYPE": "float16_t", "D_TYPE": "float16_t"}),
        ("snake_bf16", "snake.comp", {"DATA_A_BF16": "1", "DATA_D_BF16": "1", "A_TYPE": "uint16_t", "D_TYPE": "uint16_t"}),
        ("pool1d_f32", "pool1d.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"})),
        ("pool1d_subgroup_f32", "pool1d.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float", "USE_SUBGROUP": "1"})),
        ("pool2d_f32", "pool2d.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"})),
        ("pool2d_subgroup_f32", "pool2d.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float", "USE_SUBGROUP": "1"})),
        ("rwkv_wkv6_f32", "wkv6.comp", merge_maps(base_dict, {"A_TYPE": "float"})),
        ("gated_linear_attn_f32", "gla.comp", merge_maps(base_dict, {"A_TYPE": "float"})),
        ("lightning_indexer_f32", "lightning_indexer.comp", {"FLOAT_TYPE": "float", "FLOAT_TYPEV4": "vec4", "DATA_A_IQ4_NL": "1"}),
        ("rwkv_wkv7_f32", "wkv7.comp", merge_maps(base_dict, {"A_TYPE": "float"})),
        ("gated_delta_net_f32", "gated_delta_net.comp", merge_maps(base_dict, {"FLOAT_TYPE": "float", "USE_SUBGROUP_ADD": "1", "USE_SUBGROUP_CLUSTERED": "1"})),
        ("gated_delta_net_f32_nocluster", "gated_delta_net.comp", merge_maps(base_dict, {"FLOAT_TYPE": "float", "USE_SUBGROUP_ADD": "1", "USE_SUBGROUP_CLUSTERED": "0"})),
        ("gated_delta_net_f32_shmem", "gated_delta_net.comp", merge_maps(base_dict, {"FLOAT_TYPE": "float", "USE_SUBGROUP_ADD": "0", "USE_SUBGROUP_CLUSTERED": "0"})),
        ("opt_step_adamw_f32", "opt_step_adamw.comp", merge_maps(base_dict, {"A_TYPE": "float"})),
        ("opt_step_sgd_f32", "opt_step_sgd.comp", merge_maps(base_dict, {"A_TYPE": "float"})),
        ("solve_tri_f32", "solve_tri.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("conv2d_dw_whcn_f32", "conv2d_dw.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "WHCN": "1"})),
        ("conv2d_dw_cwhn_f32", "conv2d_dw.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "CWHN": "1"})),
        ("conv2d_dw_whcn_f16_f32", "conv2d_dw.comp", merge_maps(base_dict, {"A_TYPE": "float16_t", "B_TYPE": "float", "D_TYPE": "float", "WHCN": "1"})),
        ("conv2d_dw_cwhn_f16_f32", "conv2d_dw.comp", merge_maps(base_dict, {"A_TYPE": "float16_t", "B_TYPE": "float", "D_TYPE": "float", "CWHN": "1"})),
        ("roll_f32", "roll.comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float"})),
        ("add_id_f32", "add_id.comp", merge_maps(base_dict, {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float"})),
        ("multi_add_f32", "multi_add.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "FLOAT_TYPE": "float", "ADD_RMS": "0"}),
        ("multi_add_rms_f32", "multi_add.comp", {"A_TYPE": "float", "B_TYPE": "float", "D_TYPE": "float", "FLOAT_TYPE": "float", "ADD_RMS": "1"}),
        ("ssm_scan_f32", "ssm_scan.comp", {"A_TYPE": "float"}),
        ("ssm_scan_subgroup_f32", "ssm_scan.comp", {"A_TYPE": "float", "USE_SUBGROUP_ADD": "1"}),
        ("ssm_scan_prefill_f32", "ssm_scan_prefill.comp", {}),
        ("ssm_conv_f32", "ssm_conv.comp", {"A_TYPE": "float"}),
        ("topk_moe_f32", "topk_moe.comp", {}),
    ]:
        string_to_spv(n, s, d)

    for dim_str in ("", "_3d"):
        for bda in (False, True):
            bs = "_bda" if bda else ""
            bd = "1" if bda else "0"
            string_to_spv("im2col" + dim_str + "_f32" + bs, "im2col" + dim_str + ".comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float", "D_SIZE": "4", "BDA": bd}))
            string_to_spv("im2col" + dim_str + "_f32_f16" + bs, "im2col" + dim_str + ".comp", merge_maps(base_dict, {"A_TYPE": "float", "D_TYPE": "float16_t", "D_SIZE": "2", "BDA": bd}))

    for tr in (False, True):
        for un in (False, True):
            for af16 in (False, True):
                defs = {"A_TYPE": "float16_t" if af16 else "float", "B_TYPE": "float", "D_TYPE": "float", "USE_COLLECTIVES": "1", "UNROLL": "[[unroll]]" if un else ""}
                if tr:
                    defs["TRANSPOSE"] = "1"
                name = ("conv_transpose_2d" if tr else "conv2d") + ("_f16" if af16 else "") + "_f32"
                string_to_spv(name + ("_unroll" if un else ""), "conv2d_mm.comp", defs)
    for un in (False, True):
        for af16 in (False, True):
            defs = {"A_TYPE": "float16_t" if af16 else "float", "B_TYPE": "float", "D_TYPE": "float", "UNROLL": "[[unroll]]" if un else ""}
            name = "conv3d" + ("_f16" if af16 else "") + "_f32"
            string_to_spv(name + ("_unroll" if un else ""), "conv3d_mm.comp", defs)

    def run_compile(task):
        name, in_path, out_path, defines, coopmat = task
        needs_spv16 = ("_cm2" in name) or ("gated_delta_net_f32_cm1" in name)
        target_env = "--target-env=vulkan1.3" if needs_spv16 else "--target-env=vulkan1.2"
        cmd = [glslc, "-fshader-stage=compute", target_env, in_path, "-o", out_path]
        if not coopmat and "bf16" not in name and "rope" not in name and "_dot2" not in name:
            cmd.append("-O")
        for k, v in defines.items():
            cmd.append(f"-D{k}={v}")
        res = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
        if res.returncode != 0 or res.stderr.strip():
            raise RuntimeError(f"glslc failed for {name}: {' '.join(cmd)}\n{res.stderr}")
        return (name, out_path)

    if compile_tasks:
        with ThreadPoolExecutor(max_workers=12) as ex:
            compiled = list(ex.map(run_compile, compile_tasks))
        shader_entries.extend(compiled)

    shader_entries.sort(key=lambda x: x[0])

    hdr = ["#include <cstdint>\n\n"]
    src = [f'#include "{os.path.basename(target_hpp)}"\n\n']

    for name, path in shader_entries:
        hdr.append(f"extern const uint64_t {name}_len;\n")
        hdr.append(f"extern const unsigned char {name}_data[];\n\n")
        if input_base != "":
            data = open(path, "rb").read()
            src.append(f"const uint64_t {name}_len = {len(data)};\n")
            src.append(f"const unsigned char {name}_data[{len(data)}] = {{\n")
            for i in range(0, len(data), 12):
                src.append(",".join(f"0x{b:x}" for b in data[i:i+12]) + ",\n")
            src.append("};\n\n")

    suffixes = ("_f32", "_f16")
    for op in ("add", "sub", "mul", "div", "add_rms"):
        hdr.append(f"extern const void * {op}_data[2][2][2];\n")
        hdr.append(f"extern const uint64_t {op}_len[2][2][2];\n")
        op_file = "add.comp" if op == "add_rms" else f"{op}.comp"
        if input_base == op_file:
            rows_d, rows_l = [], []
            for t0 in range(2):
                r1_d, r1_l = [], []
                for t1 in range(2):
                    r2_d = ",".join(f"{op}{suffixes[t0]}{suffixes[t1]}{suffixes[t2]}_data" for t2 in range(2))
                    r2_l = ",".join(f"{op}{suffixes[t0]}{suffixes[t1]}{suffixes[t2]}_len" for t2 in range(2))
                    r1_d.append("{" + r2_d + "}")
                    r1_l.append("{" + r2_l + "}")
                rows_d.append("{" + ",".join(r1_d) + "}")
                rows_l.append("{" + ",".join(r1_l) + "}")
            src.append(f"const void * {op}_data[2][2][2] = {{" + ", ".join(rows_d) + "};\n")
            src.append(f"const uint64_t {op}_len[2][2][2] = {{" + ", ".join(rows_l) + "};\n")

    for btype in ("f16", "f32"):
        for tname in TYPE_NAMES:
            hdr.append(f"extern const void * arr_dmmv_{tname}_{btype}_f32_data[3];\n")
            hdr.append(f"extern const uint64_t arr_dmmv_{tname}_{btype}_f32_len[3];\n")
            if input_base == "mul_mat_vec.comp":
                src.append(f"const void * arr_dmmv_{tname}_{btype}_f32_data[3] = {{mul_mat_vec_{tname}_{btype}_f32_data, mul_mat_vec_{tname}_{btype}_f32_subgroup_data, mul_mat_vec_{tname}_{btype}_f32_subgroup_no_shmem_data}};\n")
                src.append(f"const uint64_t arr_dmmv_{tname}_{btype}_f32_len[3] = {{mul_mat_vec_{tname}_{btype}_f32_len, mul_mat_vec_{tname}_{btype}_f32_subgroup_len, mul_mat_vec_{tname}_{btype}_f32_subgroup_no_shmem_len}};\n")
            if btype == "f16":
                continue
            hdr.append(f"extern const void * arr_dmmv_id_{tname}_{btype}_f32_data[3];\n")
            hdr.append(f"extern const uint64_t arr_dmmv_id_{tname}_{btype}_f32_len[3];\n")
            if input_base == "mul_mat_vec.comp":
                src.append(f"const void * arr_dmmv_id_{tname}_{btype}_f32_data[3] = {{mul_mat_vec_id_{tname}_{btype}_f32_data, mul_mat_vec_id_{tname}_{btype}_f32_subgroup_data, mul_mat_vec_id_{tname}_{btype}_f32_subgroup_no_shmem_data}};\n")
                src.append(f"const uint64_t arr_dmmv_id_{tname}_{btype}_f32_len[3] = {{mul_mat_vec_id_{tname}_{btype}_f32_len, mul_mat_vec_id_{tname}_{btype}_f32_subgroup_len, mul_mat_vec_id_{tname}_{btype}_f32_subgroup_no_shmem_len}};\n")

    if input_base == "" and target_hpp:
        new_h = "".join(hdr)
        old_h = open(target_hpp, "r", encoding="utf-8").read() if os.path.exists(target_hpp) else ""
        if old_h != new_h:
            open(target_hpp, "w", encoding="utf-8", newline="\n").write(new_h)
    if target_cpp:
        open(target_cpp, "w", encoding="utf-8", newline="\n").write("".join(src))

if __name__ == "__main__":
    main()
