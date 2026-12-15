#!/usr/bin/env python3
"""Writes the GitHub Release page text for LabPulse.

Inputs come from earlier CI steps, so the notes only state what was actually checked:
  --check   JSON from scripts/ci/check_apk.py (size, SHA-256, signer, permissions, models)
  --tests   one or more JUnit XML result folders (unit and emulator tests)
  --since   commit of the previous release (changes are listed from there; empty = last 15 commits)
  --repo    owner/name, for the stable download link
"""
from __future__ import annotations

import argparse
import glob
import json
import os
import subprocess
import sys
import xml.etree.ElementTree as ET


def test_totals(dirs: list[str]) -> dict[str, dict[str, int]]:
    """Returns {folder label: {tests, failed, skipped}} from JUnit XML files."""
    out: dict[str, dict[str, int]] = {}
    for label_dir in dirs:
        label, _, d = label_dir.partition("=") if "=" in label_dir else (os.path.basename(label_dir.rstrip("/\\")), "", label_dir)
        t = {"tests": 0, "failed": 0, "skipped": 0}
        for f in glob.glob(os.path.join(d, "**", "*.xml"), recursive=True):
            try:
                root = ET.parse(f).getroot()
            except ET.ParseError:
                continue
            suites = [root] if root.tag == "testsuite" else root.findall("testsuite")
            for s in suites:
                t["tests"] += int(s.get("tests", 0))
                t["failed"] += int(s.get("failures", 0)) + int(s.get("errors", 0))
                t["skipped"] += int(s.get("skipped", 0))
        if t["tests"]:
            out[label] = t
    return out


def changes(since: str) -> list[str]:
    rng = f"{since}..HEAD" if since else "-15"
    args = ["git", "log", "--no-merges", "--pretty=format:%h %s"] + ([rng] if since else [rng, "HEAD"])
    try:
        lines = subprocess.run(args, capture_output=True, text=True, check=True).stdout.splitlines()
    except (subprocess.CalledProcessError, FileNotFoundError):
        return []
    return [l for l in lines if l.strip()][:30]


def mb(n: int) -> str:
    return f"{n / 1_073_741_824:.2f} GB" if n >= 1_073_741_824 else f"{n / 1_048_576:.1f} MB"


def render(check: dict, tests: dict, log: list[str], repo: str, sha: str) -> str:
    apk_link = f"https://github.com/{repo}/releases/latest/download/LabPulse.apk" if repo else "LabPulse.apk (below)"
    model = check.get("default_model") or {}
    failed = [c for c in check.get("checks", []) if c["status"] == "fail"]
    warned = [c for c in check.get("checks", []) if c["status"] == "warn"]
    passed = [c for c in check.get("checks", []) if c["status"] == "pass"]
    L: list[str] = []
    L += [f"## LabPulse {check.get('version_name', '?')}",
          "",
          "A physics lab in your pocket, guided by on-device AI. The phone is the apparatus: hang it as a pendulum "
          "(gyroscope) or tilt it on a board for friction (accelerometer). The AI model runs fully offline.",
          "",
          f"Built from `{sha[:7]}`. This is the only release; every push to `main` replaces it.",
          "",
          "### 📱 Install on the phone",
          f"1. On the phone, open **{apk_link}** in Chrome.",
          "2. Tap the downloaded **LabPulse.apk**. If asked, allow *Install unknown apps* for Chrome, then tap **Install**.",
          "3. Open LabPulse → **AI bench** → pick a model → **Download** (Wi-Fi, once). Then you can switch to Airplane mode.",
          "4. Updating: install the new APK over the old one. Downloaded models are kept.",
          "",
          "### 🧾 This build",
          "| | |",
          "|---|---|",
          f"| Version | {check.get('version_name')} (code {check.get('version_code')}) |",
          f"| APK size | {mb(int(check.get('bytes', 0)))} |",
          f"| APK SHA-256 | `{check.get('sha256')}` |",
          f"| Signing certificate SHA-256 | `{check.get('cert_sha256')}` |",
          f"| Android | {check.get('min_sdk')}+ (Android 8.0+), CPU {', '.join(check.get('abis', []))} |",
          f"| Permissions | {', '.join(p.split('.')[-1] for p in check.get('permissions', []))} |",
          f"| Default AI model | {model.get('title', '?')} — {mb(int(model.get('bytes', 0)))}, downloaded on first use |",
          "",
          "Models are stored at `Android/data/com.psl.lab/files/models/` on the phone and checked by size and SHA-256 "
          "before loading. The AI bench shows each model as Verified, Partial or Mismatch.",
          ""]
    L += ["### ✅ Checks passed before publishing"]
    if tests:
        for label, t in tests.items():
            skip = f", {t['skipped']} skipped" if t["skipped"] else ""
            L.append(f"- **{label}**: {t['tests'] - t['failed'] - t['skipped']}/{t['tests']} passed{skip}")
    L.append(f"- **APK safety checks**: {len(passed)}/{len(check.get('checks', []))} passed"
             + (f", {len(warned)} warning(s)" if warned else ""))
    L += ["", "<details><summary>APK checks</summary>", ""]
    L += [f"- {'✅' if c['status'] == 'pass' else '⚠️' if c['status'] == 'warn' else '❌'} {c['name']}" + (f": {c['detail']}" if c['detail'] else "")
          for c in check.get("checks", [])]
    L += ["", "</details>", ""]
    if failed:
        L += ["> ❌ Some checks failed; this build should not have been published.", ""]
    if log:
        L += ["### 🔄 Changes", ""] + [f"- {l}" for l in log] + [""]
    L += ["### 🔍 Verify",
          "- **On the phone:** LabPulse home shows the version and AI model status; AI bench → **Verify** re-hashes the model.",
          "- **From a laptop:** `scripts/check-phone.ps1 -Hash` lists the installed version and every model file with its SHA-256 status.",
          "- **APK file:** compare `sha256sum LabPulse.apk` with `LabPulse.apk.sha256` attached below.",
          "",
          "### ⚠️ Known limits",
          "- Practice tool for students; it does not replace the official board practical exam.",
          "- First model download is 0.3–2 GB; use Wi-Fi. Gated Gemma models need a Hugging Face token.",
          "- GPU speed depends on the phone; if GPU loading fails, the app falls back to CPU and says so.",
          ""]
    return "\n".join(L)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", required=True)
    ap.add_argument("--tests", nargs="*", default=[], help="LABEL=dir or dir")
    ap.add_argument("--since", default="")
    ap.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", ""))
    ap.add_argument("--sha", default=os.environ.get("GITHUB_SHA", ""))
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    with open(a.check, encoding="utf-8") as f:
        check = json.load(f)
    sha = a.sha or subprocess.run(["git", "rev-parse", "HEAD"], capture_output=True, text=True).stdout.strip()
    text = render(check, test_totals(a.tests), changes(a.since), a.repo, sha)
    with open(a.out, "w", encoding="utf-8") as f:
        f.write(text)
    print(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
