#!/usr/bin/env python3
"""Safety checks on the built APK before it is published for anyone to install.

Fails (exit 1) if any hard check fails. Writes a JSON summary used by release_notes.py.

  python scripts/ci/check_apk.py LabPulse.apk --json apk-check.json [--build-tools DIR]
"""
from __future__ import annotations

import argparse
import glob
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import zipfile

PACKAGE = "com.psl.lab"
ALLOWED_PERMISSIONS = {
    "android.permission.INTERNET",               # one-time model download only
    "android.permission.ACCESS_NETWORK_STATE",   # "are we online?" before downloading
    "android.permission.HIGH_SAMPLING_RATE_SENSORS",  # >200 Hz gyroscope for the pendulum
    "android.permission.WAKE_LOCK",              # androidx WorkManager (library internal)
    f"{PACKAGE}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",  # androidx core (app-private)
}
REQUIRED_ABI = "arm64-v8a"
REQUIRED_LIBS = {"liblitertlm_jni.so", "libllm_inference_engine_jni.so"}  # LiteRT-LM + MediaPipe runtimes
MAX_APK_MB = 80
MIN_SDK = 26
SECRET_PATTERNS = {
    "Hugging Face token": re.compile(rb"hf_[A-Za-z0-9]{30,}"),
    "GitHub token": re.compile(rb"(ghp|gho|ghs|ghu)_[A-Za-z0-9]{36}|github_pat_[A-Za-z0-9_]{50,}"),
    "Private key": re.compile(rb"-----BEGIN (RSA |EC |OPENSSH |)PRIVATE KEY-----"),
    "AWS key": re.compile(rb"AKIA[0-9A-Z]{16}"),
    "Google API key": re.compile(rb"AIza[0-9A-Za-z_\-]{35}"),
}
MODEL_EXTENSIONS = (".litertlm", ".task", ".bin")


class Report:
    def __init__(self) -> None:
        self.checks: list[dict] = []

    def add(self, name: str, ok: bool, detail: str = "", warn_only: bool = False) -> None:
        status = "pass" if ok else ("warn" if warn_only else "fail")
        self.checks.append({"name": name, "status": status, "detail": detail})
        icon = {"pass": "PASS", "warn": "WARN", "fail": "FAIL"}[status]
        print(f"[{icon}] {name}" + (f": {detail}" if detail else ""))

    @property
    def failed(self) -> bool:
        return any(c["status"] == "fail" for c in self.checks)


def find_build_tools(explicit: str | None) -> str | None:
    if explicit:
        return explicit
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or os.path.expanduser(
        "~/AppData/Local/Android/Sdk" if os.name == "nt" else "~/Android/Sdk")
    dirs = sorted(glob.glob(os.path.join(sdk, "build-tools", "*")), reverse=True)
    return dirs[0] if dirs else None


def tool(bt: str | None, name: str) -> str | None:
    if bt:
        for cand in (name, name + ".exe", name + ".bat"):
            p = os.path.join(bt, cand)
            if os.path.exists(p):
                return p
    return shutil.which(name)


def run(cmd: list[str]) -> tuple[int, str]:
    p = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return p.returncode, (p.stdout or "") + (p.stderr or "")


def check_signature(apk: str, bt: str | None, r: Report, info: dict) -> None:
    apksigner = tool(bt, "apksigner")
    if not apksigner:
        r.add("Signature valid", False, "apksigner not found")
        return
    code, out = run([apksigner, "verify", "--verbose", "--print-certs", apk])
    v2 = re.search(r"Verified using v[23] scheme[^:]*: true", out) is not None
    cert = re.search(r"Signer #1 certificate SHA-256 digest: ([0-9a-f]+)", out)
    info["cert_sha256"] = cert.group(1) if cert else None
    r.add("Signature valid (APK Signature Scheme v2+)", code == 0 and v2, info["cert_sha256"] or out.strip()[:200])


def check_manifest(apk: str, bt: str | None, r: Report, info: dict) -> None:
    aapt2 = tool(bt, "aapt2")
    if not aapt2:
        r.add("Manifest readable", False, "aapt2 not found")
        return
    _, out = run([aapt2, "dump", "badging", apk])
    pkg = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", out)
    info["package"], info["version_code"], info["version_name"] = pkg.groups() if pkg else (None, "0", None)
    min_sdk = re.search(r"minSdkVersion:'(\d+)'", out)
    tgt_sdk = re.search(r"targetSdkVersion:'(\d+)'", out)
    info["min_sdk"] = int(min_sdk.group(1)) if min_sdk else None
    info["target_sdk"] = int(tgt_sdk.group(1)) if tgt_sdk else None
    perms = sorted(set(re.findall(r"uses-permission: name='([^']+)'", out)))
    info["permissions"] = perms
    r.add("Package name", info["package"] == PACKAGE, str(info["package"]))
    r.add("Version set", int(info["version_code"]) > 0, f"{info['version_name']} (code {info['version_code']})")
    r.add("Minimum Android", info["min_sdk"] == MIN_SDK, f"API {info['min_sdk']} (Android 8.0+)")
    extra = [p for p in perms if p not in ALLOWED_PERMISSIONS]
    r.add("Permissions limited to allowlist", not extra,
          ", ".join(p.rsplit(".", 1)[-1] for p in perms) + (f" | NOT ALLOWED: {extra}" if extra else ""))
    r.add("Not debuggable", "application-debuggable" not in out)
    _, xml = run([aapt2, "dump", "xmltree", apk, "--file", "AndroidManifest.xml"])
    r.add("Backup disabled (allowBackup=false)", re.search(r"allowBackup\(0x[0-9a-f]+\)=(false|\(type 0x12\)0x0\b)", xml) is not None)
    r.add("Users keep downloaded models on uninstall (hasFragileUserData)",
          re.search(r"hasFragileUserData\(0x[0-9a-f]+\)=(true|\(type 0x12\)0xffffffff)", xml) is not None)
    r.add("No cleartext HTTP allowed",
          re.search(r"usesCleartextTraffic\(0x[0-9a-f]+\)=(true|\(type 0x12\)0xffffffff)", xml) is None)


def check_models_json(z: zipfile.ZipFile, r: Report, info: dict) -> None:
    try:
        cfg = json.loads(z.read("assets/models.json"))
        models = cfg["models"]
        ids = [m["id"] for m in models]
        problems = []
        if len(set(ids)) != len(ids):
            problems.append("duplicate ids")
        if cfg.get("default") not in ids:
            problems.append("default not in list")
        for m in models:
            f = m["file"]
            if not f.lower().endswith(MODEL_EXTENSIONS) or "/" in f or "\\" in f or ".." in f:
                problems.append(f"{m['id']}: bad file name")
            if "url" in m and not str(m["url"]).startswith("https://"):
                problems.append(f"{m['id']}: url must be https")
            if not m.get("gated"):
                if not re.fullmatch(r"[0-9a-f]{64}", str(m.get("sha256", ""))):
                    problems.append(f"{m['id']}: open model needs sha256")
                if not int(m.get("bytes", 0)) > 0:
                    problems.append(f"{m['id']}: needs bytes")
        default = next((m for m in models if m["id"] == cfg.get("default")), None)
        info["default_model"] = default and {"id": default["id"], "title": default.get("title"),
                                             "bytes": default.get("bytes"), "file": default["file"]}
        info["models"] = [{"id": m["id"], "title": m.get("title"), "bytes": m.get("bytes"),
                           "gated": bool(m.get("gated"))} for m in models]
        r.add("Model list valid (https, sizes, SHA-256)", not problems, "; ".join(problems) or f"{len(models)} models")
    except Exception as e:  # noqa: BLE001
        r.add("Model list valid", False, f"assets/models.json: {e}")


def check(apk: str, bt: str | None, r: Report) -> dict:
    info: dict = {"file": os.path.basename(apk)}
    with open(apk, "rb") as f:
        data = f.read()
    info["bytes"] = len(data)
    info["sha256"] = hashlib.sha256(data).hexdigest()
    mb = len(data) / 1024 / 1024
    r.add("APK size", mb <= MAX_APK_MB, f"{mb:.1f} MB (budget {MAX_APK_MB} MB)")

    check_signature(apk, bt, r, info)
    check_manifest(apk, bt, r, info)

    with zipfile.ZipFile(apk) as z:
        names = z.namelist()
        bad = z.testzip()
        r.add("ZIP integrity (CRC of every entry)", bad is None, bad or f"{len(names)} entries")
        abis = sorted({n.split("/")[1] for n in names if n.startswith("lib/") and n.count("/") == 2})
        libs = {n.rsplit("/", 1)[1] for n in names if n.startswith(f"lib/{REQUIRED_ABI}/")}
        info["abis"] = abis
        r.add("Phone ABI only", abis == [REQUIRED_ABI], ", ".join(abis))
        missing = REQUIRED_LIBS - libs
        r.add("Both AI runtimes packaged", not missing, "LiteRT-LM + MediaPipe" if not missing else f"missing {sorted(missing)}")
        bundled = [n for n in names if n.lower().endswith(MODEL_EXTENSIONS) and z.getinfo(n).file_size > 10_000_000]
        r.add("No model weights bundled (downloaded separately)", not bundled, ", ".join(bundled))

        hits = []
        for n in names:
            blob = z.read(n)
            hits += [f"{label} in {n}" for label, rx in SECRET_PATTERNS.items() if rx.search(blob)]
        r.add("No secrets / tokens / keys inside", not hits, "; ".join(hits[:5]))
        check_models_json(z, r, info)

    # 16 KB page alignment: required by Google Play for new apps, not for sideloading.
    zipalign = tool(bt, "zipalign")
    if zipalign:
        code, _ = run([zipalign, "-c", "-P", "16", "4", apk])
        r.add("16 KB page-aligned native libs", code == 0, "" if code == 0 else "only needed for Play Store", warn_only=True)
    return info


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("apk")
    ap.add_argument("--json", help="write summary JSON here")
    ap.add_argument("--build-tools", help="Android build-tools dir (default: newest in ANDROID_HOME)")
    a = ap.parse_args()
    r = Report()
    info = check(a.apk, find_build_tools(a.build_tools), r)
    info["checks"] = r.checks
    if a.json:
        with open(a.json, "w", encoding="utf-8") as f:
            json.dump(info, f, indent=2)
    n_fail = sum(c["status"] == "fail" for c in r.checks)
    print(f"\n{len(r.checks)} checks, {n_fail} failed")
    return 1 if r.failed else 0


if __name__ == "__main__":
    sys.exit(main())
