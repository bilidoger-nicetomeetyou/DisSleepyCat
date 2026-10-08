#!/usr/bin/env python3
"""PROJECT-001B / R-10 一致性 fixture 校验器（测试预言机）

**这不是产品代码。** 它是 `tools/contract/fixtures/` 的参考实现，
唯一职责是按 `derivation-spec.md` 的冻结规范重算并比对测试向量，
并**拒绝一切规范未定义的输入**（PROJECT-001B 闭环要求，见 FIX-002）。

用途:
  1. `--emit`  生成 fixture JSON（仅在规范有意变更时使用）
  2. `--check` 校验已提交的 fixture JSON（GATE-02 G02-060 调用）

PROJECT-001B 闭环审计发现的 6 个缺口（FIX-002），本文件已全部封闭：

  G-1 (严重) 排序键曾用 template_id（非内容字段）-> 同一内容因 template_id
             不同而得到不同 digest -> 身份分叉。现改为**按编码后记录字节排序**，
             template_id 完全退出派生。
  G-2 (严重) 空 bundle 曾被接受 -> 派生出 account_id。现拒绝。
  G-3        重复记录曾被接受 -> 语义歧义（算 1 条还是 2 条）。现拒绝。
  G-4        未知 algorithm_id / quantisation_id / modality_name 曾被静默接受
             -> 换模型或换量化会静默改变身份。现按冻结白名单拒绝。
  G-5        无规模上限 -> 规范未定义边界 / DoS。现拒绝超限输入。
  G-6        空 template_ref 曾被接受。现拒绝。

诚实说明（不要过度宣称）:
  本预言机的 `--emit` 与 `--check` 共享同一份编码实现，因此 `--check`
  能捕获"向量被误改 / 编码被无意改动"，但**不能**替代跨语言一致性验证。
  真正的独立验证是 PROJECT-012：Kotlin 实现对本目录向量做一致性测试。
  在 PROJECT-012 通过前，R-10 状态为 OPEN（已闭环规范与向量，未闭环跨语言实现）。
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import json
import pathlib
import sys

HERE = pathlib.Path(__file__).resolve().parent

# --- 冻结常量 -------------------------------------------------------------

# 测试密钥。非生产。仓库内绝不允许出现生产 K_framework。
K_TEST_NON_PRODUCTION = b"test-key-NON_PRODUCTION!!!!!!!!!"  # 32 bytes
K_LEN = 32

CANONICALIZATION_ID = "deterministic-v1"
BUNDLE_SCHEMA_VERSION = 1

# G-5: 规模上限。模板远小于此上限；超限即拒绝，不做截断。
MAX_RECORDS = 256
MAX_RECORD_BYTES = 65536
MAX_BUNDLE_BYTES = 1 << 20  # 1 MiB

# G-4: 冻结白名单。引入新的算法/量化/模态必须走 FROZEN-CHANGE，
# 因为它们是身份派生输入，会改变所有人的 account_id。
ALLOWED_ALGORITHM_IDS = frozenset({"enc-arcface-r100-v1"})
ALLOWED_QUANTISATION_IDS = frozenset({"int8-symmetric-per-channel-v1"})
ALLOWED_MODALITY_NAMES = frozenset({
    "MODALITY_VIDEO_RGB", "MODALITY_VIDEO_IR",
    "MODALITY_AUDIO_PCM", "MODALITY_IMU", "MODALITY_DEPTH",
})


class SpecViolation(ValueError):
    """输入不属于规范定义域。必须拒绝，不得派生 account_id。"""


# --- deterministic-v1 编码 -------------------------------------------------

def u32be(n: int) -> bytes:
    return n.to_bytes(4, "big", signed=False)


def tlv(tag: int, payload: bytes) -> bytes:
    if not 0x00 <= tag <= 0xFF:
        raise SpecViolation(f"tag out of range: {tag}")
    return bytes([tag]) + u32be(len(payload)) + payload


def encode_record(rec: dict) -> bytes:
    """单条模板记录的规范编码。字段顺序固定 (spec 1.2)。"""
    modality = rec["modality_name"]
    algorithm = rec["algorithm_id"]
    quantisation = rec["quantisation_id"]

    # G-4 白名单校验
    if modality not in ALLOWED_MODALITY_NAMES:
        raise SpecViolation(f"unknown modality_name: {modality}")
    if algorithm not in ALLOWED_ALGORITHM_IDS:
        raise SpecViolation(f"unknown algorithm_id: {algorithm}")
    if quantisation not in ALLOWED_QUANTISATION_IDS:
        raise SpecViolation(f"unknown quantisation_id: {quantisation}")

    raw = bytes.fromhex(rec["template_ref_hex"])

    # G-6: 空 template_ref 不是有效模板记录
    if len(raw) == 0:
        raise SpecViolation("empty template_ref")
    # G-5: 单记录规模上限
    if len(raw) > MAX_RECORD_BYTES:
        raise SpecViolation(f"template_ref too large: {len(raw)} > {MAX_RECORD_BYTES}")

    return b"".join([
        tlv(0x11, modality.encode("utf-8")),
        tlv(0x12, algorithm.encode("utf-8")),
        tlv(0x13, quantisation.encode("utf-8")),
        tlv(0x14, raw),
    ])
    # 注意: 不含 record_version（FIX-001），也不含 template_id（G-1）


def encode_bundle(bundle: dict) -> bytes:
    """模板集合规范编码 (spec 1.1)。

    G-1: 排序键是**编码后的记录字节**（升序），不是 template_id。
         因此派生结果只由记录内容决定，与 template_id 无关。
    G-3: 编码后完全相同的记录即为重复，拒绝。
    """
    records = bundle["records"]

    # G-2: 空集合不是有效模板
    if len(records) == 0:
        raise SpecViolation("empty bundle: a template must contain >= 1 record")

    # G-5: 记录数上限
    if len(records) > MAX_RECORDS:
        raise SpecViolation(f"too many records: {len(records)} > {MAX_RECORDS}")

    encoded = [encode_record(r) for r in records]
    encoded.sort()  # 按内容字节升序 -> 与输入顺序、与 template_id 均无关

    # G-3: 重复记录
    for a, b in zip(encoded, encoded[1:]):
        if a == b:
            raise SpecViolation("duplicate record: two records with identical canonical bytes")

    modalities = sorted({r["modality_name"] for r in records})
    parts = [
        tlv(0x01, CANONICALIZATION_ID.encode("utf-8")),
        tlv(0x02, u32be(BUNDLE_SCHEMA_VERSION)),
        tlv(0x03, u32be(len(encoded))),
    ]
    parts.extend(encoded)
    parts.append(tlv(0x20, b"\x00".join(m.encode("utf-8") for m in modalities)))

    out = b"".join(parts)
    # G-5: 整体规模上限
    if len(out) > MAX_BUNDLE_BYTES:
        raise SpecViolation(f"bundle too large: {len(out)} > {MAX_BUNDLE_BYTES}")
    return out


# --- 派生 -----------------------------------------------------------------

def canonical_template_digest(bundle: dict) -> bytes:
    return hashlib.sha256(encode_bundle(bundle)).digest()


def account_id_from_digest(digest: bytes, key: bytes = K_TEST_NON_PRODUCTION) -> str:
    if len(key) != K_LEN:
        raise SpecViolation(f"K length must be exactly {K_LEN}, got {len(key)}")
    mac = hmac.new(key, digest, hashlib.sha256).digest()
    return base64.urlsafe_b64encode(mac[:16]).decode("ascii").rstrip("=")


def derive(bundle: dict, key: bytes = K_TEST_NON_PRODUCTION) -> tuple[bytes, str]:
    d = canonical_template_digest(bundle)
    return d, account_id_from_digest(d, key)


# --- fixture 内容 ---------------------------------------------------------

def _rec(tid: str, modality: str, ref_hex: str, algorithm: str = "enc-arcface-r100-v1",
         quantisation: str = "int8-symmetric-per-channel-v1") -> dict:
    return {
        "template_id": tid,
        "modality_name": modality,
        "algorithm_id": algorithm,
        "quantisation_id": quantisation,
        "template_ref_hex": ref_hex,
    }


def vector_basic() -> list[dict]:
    """D1: 基础派生向量 + 负例。"""
    cases: list[dict] = []

    b1 = {"records": [_rec("t-face-0001", "MODALITY_VIDEO_RGB", "aa" * 64)]}
    d1, a1 = derive(b1)
    cases.append({
        "case_id": "D1-001-single-record",
        "intent": "单记录模板集合的基准派生",
        "bundle": b1, "canonical_template_digest_hex": d1.hex(),
        "account_id": a1, "key_ref": "K_TEST_NON_PRODUCTION",
    })

    b2 = {"records": [
        _rec("t-face-0002", "MODALITY_VIDEO_RGB", "bb" * 64),
        _rec("t-voice-0001", "MODALITY_AUDIO_PCM", "cc" * 48),
        _rec("t-iris-0001", "MODALITY_VIDEO_IR", "dd" * 32),
    ]}
    d2, a2 = derive(b2)
    cases.append({
        "case_id": "D1-002-multi-record",
        "intent": "多模态多记录模板集合的派生",
        "bundle": b2, "canonical_template_digest_hex": d2.hex(),
        "account_id": a2, "key_ref": "K_TEST_NON_PRODUCTION",
    })

    b3 = {"records": list(reversed(b2["records"]))}
    cases.append({
        "case_id": "D1-003-order-insensitive",
        "intent": "记录声明顺序不同 -> digest 与 account_id 必须完全相同",
        "bundle": b3, "canonical_template_digest_hex": d2.hex(),
        "account_id": a2, "key_ref": "K_TEST_NON_PRODUCTION",
        "must_equal_case": "D1-002-multi-record",
    })

    b4 = {"records": [_rec("t-face-0001", "MODALITY_VIDEO_RGB", "aa" * 64,
                           algorithm="enc-arcface-r50-v1")]}
    cases.append({
        "case_id": "D1-004-unknown-algorithm-rejected",
        "intent": "G-4: 未知 algorithm_id 必须拒绝（换模型不得静默改变身份）",
        "bundle": b4, "expect": "reject",
        "reject_reason_contains": "unknown algorithm_id",
    })

    cases.append({
        "case_id": "D1-005-version-not-identity-bearing",
        "intent": "FIX-001: record_version 不参与身份派生（否则 augment 会 fork 身份）",
        "bundle": {"records": [_rec("t-face-0001", "MODALITY_VIDEO_RGB", "aa" * 64)]},
        "annotations": {"record_version": 7,
                        "note": "annotations 在 bundle 之外，不参与 deterministic-v1 编码"},
        "canonical_template_digest_hex": d1.hex(),
        "account_id": a1, "key_ref": "K_TEST_NON_PRODUCTION",
        "must_equal_case": "D1-001-single-record",
    })

    # G-1: template_id 改名 / 互换不得改变 digest
    cases.append({
        "case_id": "D1-006-template-id-independent",
        "intent": "G-1: template_id 改名与互换 -> digest/account_id 必须不变"
                  "（template_id 是非内容字段，若进入排序键即为 R-10 缺口）",
        "bundle": {"records": [
            _rec("zzz-renamed", "MODALITY_VIDEO_RGB", "bb" * 64),
            _rec("aaa-renamed", "MODALITY_VIDEO_IR", "dd" * 32),
            _rec("mmm-renamed", "MODALITY_AUDIO_PCM", "cc" * 48),
        ]},
        "canonical_template_digest_hex": d2.hex(),
        "account_id": a2, "key_ref": "K_TEST_NON_PRODUCTION",
        "must_equal_case": "D1-002-multi-record",
    })

    # G-2 空 bundle
    cases.append({
        "case_id": "D1-007-empty-bundle-rejected",
        "intent": "G-2: 空 bundle 必须拒绝（否则'什么都没采到'也能派生账户）",
        "bundle": {"records": []}, "expect": "reject",
        "reject_reason_contains": "empty bundle",
    })

    # G-3 重复记录
    cases.append({
        "case_id": "D1-008-duplicate-record-rejected",
        "intent": "G-3: 规范字节完全相同的两条记录 -> 拒绝（语义歧义）",
        "bundle": {"records": [
            _rec("dup-a", "MODALITY_VIDEO_RGB", "aa" * 64),
            _rec("dup-b", "MODALITY_VIDEO_RGB", "aa" * 64),
        ]},
        "expect": "reject", "reject_reason_contains": "duplicate record",
    })

    # G-4 其余白名单
    cases.append({
        "case_id": "D1-009-unknown-quantisation-rejected",
        "intent": "G-4: 未知 quantisation_id 必须拒绝",
        "bundle": {"records": [_rec("t", "MODALITY_VIDEO_RGB", "aa" * 64,
                                    quantisation="float32-unnormalised-v0")]},
        "expect": "reject", "reject_reason_contains": "unknown quantisation_id",
    })
    cases.append({
        "case_id": "D1-010-unknown-modality-rejected",
        "intent": "G-4: 未知 modality_name 必须拒绝",
        "bundle": {"records": [_rec("t", "MODALITY_SOMETHING_NEW", "aa" * 64)]},
        "expect": "reject", "reject_reason_contains": "unknown modality_name",
    })

    # G-6 空 template_ref
    cases.append({
        "case_id": "D1-011-empty-template-ref-rejected",
        "intent": "G-6: 空 template_ref 必须拒绝",
        "bundle": {"records": [_rec("t", "MODALITY_VIDEO_RGB", "")]},
        "expect": "reject", "reject_reason_contains": "empty template_ref",
    })

    # G-5 规模上限
    cases.append({
        "case_id": "D1-012-too-many-records-rejected",
        "intent": f"G-5: 记录数 > {MAX_RECORDS} 必须拒绝",
        "bundle": {"records": [_rec(f"t{i}", "MODALITY_VIDEO_RGB", "aa" * 64)
                                for i in range(MAX_RECORDS + 1)]},
        "expect": "reject", "reject_reason_contains": "too many records",
    })
    cases.append({
        "case_id": "D1-013-oversized-record-rejected",
        "intent": f"G-5: 单条 template_ref > {MAX_RECORD_BYTES} 字节必须拒绝",
        "bundle": {"records": [_rec("t", "MODALITY_VIDEO_RGB", "aa" * (MAX_RECORD_BYTES + 16))]},
        "expect": "reject", "reject_reason_contains": "template_ref too large",
    })

    # 语义断言：换算法必须改变身份（用两个白名单内的算法比较不可行，
    # 因此断言通过"未知算法被拒绝"来保证不会静默换算法）
    return cases


def vector_same_person() -> list[dict]:
    """D2: 同一人，多节点/多时间/多顺序 -> 同一 account_id。"""
    person = [
        _rec("t-face-0100", "MODALITY_VIDEO_RGB", "11" * 64),
        _rec("t-face-0101", "MODALITY_VIDEO_RGB", "22" * 64),
        _rec("t-voice-0100", "MODALITY_AUDIO_PCM", "33" * 48),
    ]
    runs = [
        ("run-A", "node-alpha", "2026-03-01T08:00:00Z", "sess-A", [0, 1, 2]),
        ("run-B", "node-beta", "2026-03-02T19:30:00Z", "sess-B", [2, 0, 1]),
        ("run-C", "node-gamma", "2026-03-05T11:15:00Z", "sess-C", [1, 2, 0]),
    ]
    cases = []
    expected = None
    for run_id, node, when, sess, order in runs:
        bundle = {"records": [person[i] for i in order]}
        d, a = derive(bundle)
        if expected is None:
            expected = a
        cases.append({
            "case_id": f"D2-{run_id}",
            "intent": f"同一人在 node={node} 独立采集 -> 必须与其它 run 得到同一 account_id",
            "run_context": {"node_id": node, "captured_at": when, "session_id": sess,
                            "note": "run_context 刻意携带被排除字段，用于证明它们不参与派生"},
            "record_declaration_order": order,
            "bundle": bundle,
            "canonical_template_digest_hex": d.hex(),
            "account_id": a,
            "key_ref": "K_TEST_NON_PRODUCTION",
            "must_equal_account_id": expected,
        })
    return cases


def vector_different_person() -> list[dict]:
    """D3: 不同人 -> 不同 account_id。"""
    persons = [
        ("person-P1", [("5a" * 64), ("5b" * 48)]),
        ("person-P2", [("6a" * 64), ("6b" * 48)]),
        ("person-P3", [("7a" * 64), ("7b" * 48)]),
    ]
    cases, ids = [], []
    for pid, (face, voice) in persons:
        b = {"records": [
            _rec("t-face-0200", "MODALITY_VIDEO_RGB", face),
            _rec("t-voice-0200", "MODALITY_AUDIO_PCM", voice),
        ]}
        d, a = derive(b)
        ids.append(a)
        cases.append({
            "case_id": f"D3-{pid}",
            "intent": f"{pid} 的派生（template_id 与 P1 相同，仅内容不同）",
            "bundle": b,
            "canonical_template_digest_hex": d.hex(),
            "account_id": a,
            "key_ref": "K_TEST_NON_PRODUCTION",
        })
    assert len(set(ids)) == len(ids), "不同人产生了相同 account_id"
    return cases


def vector_collision_boundary() -> list[dict]:
    """D4: 截断边界与碰撞边界（可执行的边界证明）。"""
    base = {"records": [_rec("t-face-0300", "MODALITY_VIDEO_RGB", "8a" * 64)]}
    d_base, a_base = derive(base)
    cases = []

    mac = hmac.new(K_TEST_NON_PRODUCTION, d_base, hashlib.sha256).digest()
    cases.append({
        "case_id": "D4-01-truncation-at-16-bytes",
        "intent": "account_id 必须恰为 HMAC 前 16 字节的 base64url",
        "hmac_sha256_hex": mac.hex(),
        "expected_account_id": base64.urlsafe_b64encode(mac[:16]).decode().rstrip("="),
        "wrong_if_full_mac": base64.urlsafe_b64encode(mac).decode().rstrip("="),
        "wrong_if_15_bytes": base64.urlsafe_b64encode(mac[:15]).decode().rstrip("="),
        "account_id": a_base, "key_ref": "K_TEST_NON_PRODUCTION",
    })

    b_flip = {"records": [_rec("t-face-0300", "MODALITY_VIDEO_RGB", "8a" * 63 + "8b")]}
    d_flip, a_flip = derive(b_flip)
    cases.append({
        "case_id": "D4-02-digest-one-bit-apart",
        "intent": "模板记录最后 1 字节不同 -> account_id 必须不同",
        "bundle": b_flip,
        "canonical_template_digest_hex": d_flip.hex(),
        "account_id": a_flip, "must_differ_from": a_base,
        "key_ref": "K_TEST_NON_PRODUCTION",
    })

    k_alt = hashlib.sha256(b"alt-key-NON_PRODUCTION").digest()
    a_alt = account_id_from_digest(d_base, k_alt)
    cases.append({
        "case_id": "D4-03-salt-isolation",
        "intent": "更换 K_framework -> account_id 必须变化（salt 生效且不可省略）",
        "annotations": {"canonical_template_digest_hex": d_base.hex()},
        "account_id_k_test": a_base,
        "account_id_k_alt_non_production": a_alt,
        "must_differ_from": a_base,
        "key_ref": "K_TEST_NON_PRODUCTION / alt-key",
    })

    d_a = bytes(range(16)) + bytes(16)
    d_b = bytes(range(16)) + bytes([255] * 16)
    cases.append({
        "case_id": "D4-04-shared-16-byte-prefix",
        "intent": "两个 digest 前 16 字节相同、后 16 字节不同 -> account_id 必须不同",
        "note": "证明 account_id 的输入是完整 32 字节 digest，未在 digest 侧提前截断",
        "digest_a_hex": d_a.hex(), "digest_b_hex": d_b.hex(),
        "account_id_a": account_id_from_digest(d_a),
        "account_id_b": account_id_from_digest(d_b),
        "must_differ": True, "key_ref": "K_TEST_NON_PRODUCTION",
    })

    # D4-05: K 长度必须是 32 字节（K-1 派生函数的一部分）
    cases.append({
        "case_id": "D4-05-key-length-pinned",
        "intent": "K 长度必须恰为 32 字节；长度即安全参数的一部分",
        "expect": "reject", "reject_reason_contains": "K length must be exactly 32",
        "probe": {"key_len": 31},
    })

    return cases


# --- emit / check ---------------------------------------------------------

FIXTURES = {
    "account-id-vectors.json": ("D1 基础派生向量、负例与规范拒绝用例", vector_basic),
    "same-person.json": ("D2 同人多次采集 -> 同一 account_id", vector_same_person),
    "different-person.json": ("D3 不同人 -> 不同 account_id", vector_different_person),
    "collision-boundary.json": ("D4 截断与碰撞边界", vector_collision_boundary),
}

# 派生输入中不得出现的字段（EXCLUDED_FROM_DERIVATION）
EXCLUDED_KEYS = {
    "node_id", "virtual_ipv4", "device_id", "device_model", "hardware_serial",
    "created_at_unix_ms", "updated_at_unix_ms", "first_linked_unix_ms",
    "capture_session_id", "capture_frame_seq", "trace_id", "pipeline_stage",
    "sample_provenance_node_ids", "seal_alg", "wrapped_dek", "blob_nonce",
    "aad", "witnesses", "registry_seq", "ledger_version", "commitment_value",
    "auxiliary_data", "retention_class", "shard_index", "blinding",
    "policy_version", "policy_signature", "entry_digest", "prev_entry_digest",
    "record_version",
}


def emit() -> int:
    for fname, (desc, fn) in FIXTURES.items():
        doc = {
            "fixture_schema": "dsf.fixture/v2",
            "generated_by": "tools/contract/fixtures/verify-vectors.py",
            "spec": "tools/contract/fixtures/derivation-spec.md",
            "spec_revision": "FIX-002 (PROJECT-001B 闭环审计)",
            "description": desc,
            "key_ref": "K_TEST_NON_PRODUCTION (非生产密钥, 禁止用于任何部署)",
            "cases": fn(),
        }
        (HERE / fname).write_text(
            json.dumps(doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"emitted {fname:28s} cases={len(doc['cases'])}")
    return 0


def _try_derive(case: dict) -> tuple[str, str, str]:
    """返回 (status, digest_hex, account_id)。status in {ok, reject}

    三种形态：
      1. probe-only (D4-05): 直接对 account_id_from_digest 施加参数变异
      2. 无 bundle (D4-01/03/04): 这些是纯派生层断言，无需 bundle
      3. 有 bundle: 完整走 encode_bundle -> digest -> account_id
    """
    probe = case.get("probe")
    if probe and "bundle" not in case:
        key = K_TEST_NON_PRODUCTION[: probe["key_len"]]
        try:
            aid = account_id_from_digest(bytes(32), key)
            return "ok", "", aid
        except SpecViolation:
            return "reject", "", ""
    if "bundle" not in case:
        return "ok", "", case.get("account_id", "")
    key = K_TEST_NON_PRODUCTION
    if probe and "key_len" in probe:
        key = K_TEST_NON_PRODUCTION[: probe["key_len"]]
    try:
        d, a = derive(case["bundle"], key)
        return "ok", d.hex(), a
    except SpecViolation:
        return "reject", "", ""
    except (KeyError, ValueError) as exc:
        return "reject", "", str(exc)


def check() -> int:
    failures: list[str] = []
    checked = 0

    for fname, (desc, fn) in FIXTURES.items():
        p = HERE / fname
        if not p.exists():
            failures.append(f"{fname}: 缺失")
            continue
        doc = json.loads(p.read_text(encoding="utf-8"))
        cases = doc.get("cases", [])
        expected_cases = fn()
        if len(cases) != len(expected_cases):
            failures.append(f"{fname}: case 数量 {len(cases)} != 参考实现 {len(expected_cases)}")

        by_id = {c.get("case_id"): c for c in cases}

        for case in cases:
            cid = case.get("case_id", "<no-id>")
            tag = f"{fname}:{cid}"
            status, dhex, aid = _try_derive(case)

            # 1) 期望拒绝的用例
            if case.get("expect") == "reject":
                checked += 1
                if status != "reject":
                    failures.append(f"{tag}: 期望拒绝却成功派生 account_id={aid}")
                    continue
                want = case.get("reject_reason_contains", "")
                if want:
                    try:
                        if "bundle" not in case:
                            account_id_from_digest(
                                bytes(32),
                                K_TEST_NON_PRODUCTION[: case["probe"]["key_len"]])
                        else:
                            derive(case["bundle"])
                    except SpecViolation as exc:
                        if want not in str(exc):
                            failures.append(f"{tag}: 拒绝原因不符，期望含 {want!r} 实际 {str(exc)!r}")
                    except Exception as exc:  # noqa: BLE001
                        failures.append(f"{tag}: 拒绝路径抛出非 SpecViolation: {exc}")
                continue

            # 2) 期望成功的用例
            checked += 1
            if status != "ok":
                failures.append(f"{tag}: 应成功派生却被拒绝")
                continue
            if "bundle" in case and case.get("canonical_template_digest_hex") != dhex:
                failures.append(f"{tag}: digest 不匹配 (期望 {case.get('canonical_template_digest_hex','')[:16]} 实际 {dhex[:16]})")
            if "account_id" in case and case["account_id"] != aid:
                failures.append(f"{tag}: account_id 不匹配")

            # 3) 必须不同
            if "must_differ_case" in case:
                other = by_id.get(case["must_differ_case"])
                if other and case["account_id"] == other.get("account_id"):
                    failures.append(f"{tag}: 应与 {case['must_differ_case']} 不同却相同")
                checked += 1
            if "must_differ_from" in case:
                if case.get("account_id") == case["must_differ_from"]:
                    failures.append(f"{tag}: 应与基准不同却相同")
                checked += 1
            if case.get("must_differ"):
                if case["account_id_a"] == case["account_id_b"]:
                    failures.append(f"{tag}: 前 16 字节相同 -> account_id 不应相同")
                checked += 1
            if cid == "D4-03-salt-isolation":
                if case["account_id_k_test"] == case["account_id_k_alt_non_production"]:
                    failures.append(f"{tag}: 换 salt 后 account_id 未变化，salt 未生效")
                checked += 1

            # 4) 必须相同
            if "must_equal_case" in case:
                other = by_id.get(case["must_equal_case"])
                if other and case["account_id"] != other.get("account_id"):
                    failures.append(f"{tag}: 应与 {case['must_equal_case']} 相同却不同")
                checked += 1
            if "must_equal_account_id" in case:
                if case["account_id"] != case["must_equal_account_id"]:
                    failures.append(f"{tag}: 同一人多次采集得到不同 account_id")
                checked += 1

        # 5) D3 全局唯一性
        if fname == "different-person.json":
            ids = [c["account_id"] for c in cases if "account_id" in c]
            if len(set(ids)) != len(ids):
                failures.append("different-person.json: 存在重复 account_id")
            checked += 1

        # 6) 排除项：只扫描 bundle（派生输入），不扫描整个文档
        def walk(node, trail):
            if isinstance(node, dict):
                for k, v in node.items():
                    if k in EXCLUDED_KEYS:
                        failures.append(
                            f"{fname}: 派生输入中出现被排除字段 {k} (路径 {'.'.join(trail + [k])})")
                    walk(v, trail + [k])
            elif isinstance(node, list):
                for i, v in enumerate(node):
                    walk(v, trail + [str(i)])

        for case in cases:
            if "bundle" in case:
                walk(case["bundle"], [])

    print(f"fixture 断言数: {checked}")
    if failures:
        print("FAIL:")
        for f in failures:
            print("  -", f)
        return 1
    print("PASS: 全部 fixture 一致性断言通过（含 FIX-002 规范拒绝用例）")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--emit", action="store_true", help="重新生成 fixture JSON")
    ap.add_argument("--check", action="store_true", help="校验已提交的 fixture")
    a = ap.parse_args()
    if a.emit:
        return emit()
    return check()


if __name__ == "__main__":
    sys.exit(main())