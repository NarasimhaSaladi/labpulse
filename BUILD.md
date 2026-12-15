# LabPulse — Day-1 starter (Android)

> **Full guide:** open [docs/LabPulse_Guide.html](docs/LabPulse_Guide.html) in a browser. It covers what we're building, every sensor, the walkthrough from APK install, the validations, and the status against the concept screens.
>
> UI theme: iQOO black `#000000` + yellow `#FFD100` (`Ui.kt` + `res/values/themes.xml`). App name: **LabPulse**; package ID stays `com.psl.lab`.

This is a minimal Android app for testing the riskiest parts of the project on a real phone, following the Wed 16 / Thu 17 plan:

| Screen | What it tests | Plan item |
|---|---|---|
| **1 · AI bench** | Loads a quantised model on-device (CPU/GPU) and measures load time, **TTFT**, **decode tok/s** and prefill speed. Tests **Hindi** output and **JSON tool-call** reliability (`repeat_trial` / `proceed`), with schema validation and scripted fallback. Also shows battery %, temperature, current, projected %/hour and thermal status. Results are logged to `bench_log.csv`. | Wed: model on phone + tok/s; Hindi + JSON on day 1 |
| **2 · Pendulum** | Live **raw gyroscope** values and sample rate. Hands-free **auto start/stop** (hold still → "Release now" → records → stops), spoken steps (offline TTS), peak/zero-crossing period → **g**, amplitude, data-quality warnings, observation table, **L–T² fit**, seconds-pendulum length. Each trial is saved as a CSV trace that **Replay** can re-analyse. | Wed: gyro; Thu: pendulum pipeline |
| **3 · Friction** | Accelerometer tilt angle; detects the slip moment and gives **μ = tan θ**, with warnings ("tilted too fast", "tilted sideways"). This is a first version: tune the thresholds with real traces. | Sat preview |

Design rules followed:
- **Offline after a one-time model download.** `INTERNET` is used only by the AI bench's model download. Experiments, AI and reports never use the network, and the airplane-mode demo proves this.
- Code computes every number. The AI only sees the **Fact Sheet**, and its tool calls are validated. Invalid output falls back to the scripted flow.
- The model runtime sits behind `ai/LlmEngine`. `ai/Engines.kt` picks MediaPipe or LiteRT-LM by file extension (NPU later).
- Physics code (`physics/`) is pure Kotlin and unit-tested on the laptop with synthetic sensor traces.
- Dark theme.
- **Device checks at runtime.** A sideloaded APK ignores the manifest's `<uses-feature>`, so the home screen runs a **Phone check**. It covers gyroscope, accelerometer, light, proximity, magnetometer, microphone, offline voice (English and Hindi), battery-current reading and the thermal API. An experiment whose sensor is missing is disabled and shows the reason. A slow sensor rate (<50 Hz) produces a warning. If no voice is available, the instructions are shown as text only.

## Step 0 — Fastest: install from GitHub Releases on the phone (no cable, no Android Studio)
`.github/workflows/build.yml` runs on GitHub's servers:
- **Every push and PR:** unit tests and lint; a release APK with 17 **safety checks** (`scripts/ci/check_apk.py`: size, signature, permission allowlist, not debuggable, no backup, no cleartext HTTP, ZIP integrity, both AI runtimes, no bundled model weights, no secrets, valid `models.json`, …); **on-device tests on an Android emulator** (app smoke, real HTTPS download → cancel → resume → verify → corrupt → delete).
- **Push to `main`, and only if every job passed:** publishes **one** release `v0.1.<commit count>` with `LabPulse.apk` and `LabPulse.apk.sha256`, with notes written by `scripts/ci/release_notes.py` (install steps, version, APK SHA-256, signing cert, test counts, changes since the last release). **All older releases and tags are deleted**, so only the latest exists. The phone link never changes:
  `https://github.com/<owner>/<repo>/releases/latest/download/LabPulse.apk`
On the phone:
1. Open the link in Chrome. If the repo is private, you must be logged in to GitHub.
2. Tap the APK, allow "Install unknown apps" for Chrome, then tap **Install**.
3. **Get the model in the app:** open **AI bench**, pick a model, and tap **⬇ Download**. Then tap **Load**, and after that switch on airplane mode.
   - **Already on the phone?** The download is skipped (the model shows ✅). A file checked earlier, or an imported or adb-pushed copy with the exact expected size, counts as present.
   - **Checks before download:** internet available; a confirmation on mobile data or metered networks, and when battery is below 20% and not charging; enough free storage (model + 100 MB).
   - **During download:** progress bar, screen stays on, **Cancel** pauses. A broken connection or closed app resumes from the `.part` file (HTTP Range), so it doesn't start over.
   - **After download:** size and **SHA-256** are checked against Hugging Face's published hash before the file is used. A corrupted file is deleted.
   - **Open models (no login):** Qwen3.5-2B (~2 GB, default, LiteRT-LM), Qwen 2.5 0.5B (~550 MB, small tier) and Qwen 2.5 1.5B (~1.6 GB).
   - **Gated Gemma models:** accept the licence on Hugging Face with your account, create a *read* token (huggingface.co/settings/tokens), and paste it into the app. The token is stored only on that phone. It is never in the APK or repo, and is never sent to the CDN Hugging Face redirects to. A 401/403 error shows a "licence/token" message.
   - **No internet at the venue?** Use **📥 Offline fallback: import** with a `.task` or `.litertlm` file already in Downloads, or `scripts/push-model.ps1` over USB.
   Don't put model files in GitHub Releases: the limit is 2 GB per file, and Gemma's licence restricts redistribution.

One-time setup so updates install over the old version without an uninstall: run `.\scripts\set-signing-secret.ps1` once in the repo folder. It stores this laptop's debug signing key as the repo secret `DEBUG_KEYSTORE_BASE64`, so cloud-built and laptop-built APKs share one signature.

## Step 0b — Laptop + USB setup (fastest edit → test loop while coding)
1. Install **Android Studio** (easiest), or JDK 17 plus the Android SDK (platform 35, build-tools 35.0.1, platform-tools).
2. On the phone, go to *Settings → About phone* and tap *Build number* 7× to unlock Developer options. Then turn on **USB debugging**. vivo/iQOO phones may also need *"Install via USB"*.
3. Connect the phone by USB and accept the "Allow USB debugging" prompt. Check with `adb devices`.

## Step 1 — Get a model (pick one to start)
The app supports **two runtimes**. The runtime is chosen automatically from the file extension:

| Extension | Runtime | Notes |
|---|---|---|
| `.litertlm` | **LiteRT-LM** 0.20 (`ai/LiteRtLmEngine.kt`) | Applies the model's own chat template. If the GPU build fails, it falls back to CPU automatically and shows that on screen. The first GPU load can take ~1 min; later loads use the cache. |
| `.task` / `.bin` | **MediaPipe** LLM Inference (`ai/MediaPipeEngine.kt`) | Use the "Gemma chat template" checkbox for Gemma `.task` files. |

**The model list is config, not code:** `app/src/main/assets/models.json`. Each entry has `id`, `title`, `file`, `repo` (Hugging Face) or `url`, `bytes`, `backend` (`gpu`/`cpu`), `chatTemplate` (`none`/`gemma`), `gated` and `note`; `default` picks the preselected model. Field help is inside the file (`_help`).
- **Test other models without rebuilding:** edit a copy, run `.\scripts\push-config.ps1 -Config .\my-models.json`, then tap **Refresh** in the AI bench. The phone copy (`Android/data/com.psl.lab/files/models.json`) overrides the built-in list. A broken file is ignored with the reason shown on screen. `push-config.ps1 -Remove` goes back to the built-in list.
- The model you pick is remembered, and its GPU/CPU and template settings are applied when the file is selected.

Built-in list:
- **Qwen3.5-2B (default, LiteRT-LM GPU)** `litert-community/Qwen3.5-2B` → `Qwen3.5-2B_int8_gpu_composite_v0200.litertlm` (~2.0 GB). Open (Apache-2.0), good Hindi. Large tier.
- **Qwen3.5-2B (LiteRT-LM CPU)** → `Qwen3.5-2B_int8.litertlm` (~2.1 GB). Use it if the GPU file won't run on the phone.
- **Qwen 2.5 0.5B / 1.5B** (MediaPipe `.task`, open). Small tier and comparison.
- **Gemma 3 1B IT int4 / Gemma 3n E2B** (MediaPipe `.task`, gated: log in and accept the licence first).

Keep at least two sizes. These become your **model-switching tiers** (big when cool or charging, small when hot or on low battery).

## Step 2 — Build, install, push model (one command)
```powershell
cd C:\Users\SNA628\PocketScienceLab
.\scripts\install.ps1 -Model C:\path\to\gemma3-1b-it-int4.task
```
(Without `-Model`, the script only builds and installs. To push another model later, run `.\scripts\push-model.ps1 -Model ...`.)

## Step 3 — What to test on the phone (and write down)
**AI bench** (switch to airplane mode first to prove it runs offline):
1. Tap Refresh, then Load. Try **GPU** first; if loading fails, untick GPU (CPU).
2. Tap **Run all 4 tests** and note TTFT, tok/s, and JSON PASS/FAIL for EN and HI.
3. If the replies look odd (repeating text, extra role tags), toggle *"Wrap prompt in Gemma chat template"* and run again.
4. Repeat for each model and backend. Then run `.\scripts\pull-data.ps1` to get `bench_log.csv` and compare.
   Decision rule: choose the smallest model that gives JSON PASS in both languages and readable Hindi. If Hindi is weak, keep AI output in English and use hand-written Hindi instructions.

**Pendulum:**
1. Put the phone in a cloth pouch, tie the string, and pick 60 cm. Measure from the knot to the top of the phone. Enter the phone height; the app adds half of it.
2. Tap **Start trial**. Pull the pouch aside a little and hold it still until you hear "Release now". Then let go and don't touch it. Recording stops automatically after about 20 s or when the swing dies out.
3. Expect g ≈ 9.78 m/s². Repeat at 40, 80 and 100 cm, and the L–T² fit appears.
4. Use `pull-data.ps1` to collect the traces. They are your **replay-mode** demo data, and you can use them to tune the thresholds.
5. Type a prediction at the top, then tap **📄 Make lab record (PDF)** (tick *AI discussion in हिंदी* for Hindi). See *Lab record* below.

## Lab record (PDF + JSON)
At the end of the pendulum experiment the app writes a lab record:

| Section | Comes from |
|---|---|
| Header (black + yellow), name/class blanks, date, device | code |
| Aim, apparatus, theory (T = 2π√(L/g)), precautions | pre-written text |
| Observation table: # · L · oscillations · T · ±σ · T² · amplitude · g ± Δg · quality (flagged rows highlighted) | code, from the sensor trials |
| Calculations: mean g, Δg (ΔL/L + 2ΔT/T), L–T² slope, r², g from graph, seconds-pendulum length, % error vs 9.78 | code |
| Graphs: L–T² with best-fit line; period of each oscillation | code |
| Result: g = … ± … (graph method when ≥3 lengths and r² ≥ 0.98, else mean of trials) | code |
| Discussion: summary, 1–3 error sources, improvement | **on-device AI as JSON**, checked by code; otherwise written by code |

**Structured AI output.** The AI must answer with exactly this JSON (schema in `ai/RecordNotes.kt`, also saved in the exported JSON):
```json
{"summary": "≤400 chars", "error_sources": ["1–3 items, ≤160 chars"], "improvement": "≤220 chars"}
```
LiteRT-LM 0.20.1 and MediaPipe can't force a schema while decoding, so it is enforced in layers: the prompt shows the exact shape, decoding is greedy and stops after the first `{…}` (`GenOptions.RECORD`), and `RecordNotesValidator` checks keys, types, lengths and that **every number in the AI text is in the fact sheet** (Devanagari digits included; small counts like "trial 3" are allowed, but "5%", "8°" or "g = 10" must match the data). If anything fails, the discussion is written by code and the PDF says why.

**Files:** `Android/data/com.psl.lab/files/records/LabPulse_Pendulum_<date>.pdf` and `.json` (all measurements, the fit, the result and the AI notes). On Android 10+ the PDF is also copied to **Download/LabPulse/**, so it shows in the Files app; **Open PDF** and **Share** use that copy. The model is shared between screens (`ai/AiSession.kt`), so a model loaded in the AI bench is reused; otherwise the app offers to load the default model or make the PDF without AI.

**Friction:** Place the phone flat on a hardcover book with its top pointing up the slope. Tap Start, then lift one end of the book **slowly**. The app announces the slip angle and μ.

## Run the unit tests (laptop, no phone)
```powershell
.\gradlew.bat :app:testDebugUnitTest
```

## Project map
```
app/src/main/java/com/psl/lab/
  physics/PendulumAnalyzer.kt   period, g, amplitude, warnings, L–T² fit
  physics/SwingDetector.kt      hands-free auto start/stop state machine
  physics/SlipDetector.kt       slope slip detection → μ
  physics/TraceIO.kt            CSV traces (replay mode)
  ai/LlmEngine.kt               swappable runtime interface
  ai/Engines.kt, Runtime.kt     picks the runtime from the file extension
  ai/MediaPipeEngine.kt         MediaPipe LLM Inference (.task, CPU/GPU)
  ai/LiteRtLmEngine.kt          LiteRT-LM (.litertlm, GPU with CPU fallback)
  ai/ModelConfig.kt             loads + validates models.json (assets, or phone override)
  assets/models.json            the model list (edit to test other models)
  ai/ToolCallValidator.kt       schema validation + fallback
  ai/FactSheet.kt               fact sheet + prompts (EN/HI)
  ai/AiSession.kt               one shared model for all screens (safe load/unload)
  ai/RecordNotes.kt             lab-record notes: JSON schema, prompt, validator, code fallback
  record/PendulumRecord.kt      record numbers (Δg, graph method, % error) + JSON export
  record/LabRecordPdf.kt        A4 PDF: tables, graphs, pages (android PdfDocument)
  record/LabRecordExporter.kt   AI notes → PDF + JSON → Download/LabPulse
  metrics/DeviceMetrics.kt      battery, current, %/h, thermal
  *Activity.kt                  screens
scripts/install.ps1, push-model.ps1, push-config.ps1, pull-data.ps1
```

## Next steps (from the locked plan)
- Fri: replace the bench prompts with the real flow (predict → measure → results → AI decide/explain → viva). Add Hindi TTS strings.
- Sat: `ModelTierPolicy` (switch tier using `DeviceMetrics` thermal and battery state; load/unload only between responses), metrics overlay, action log, friction lab record (same `record/` pattern as the pendulum PDF).
- Experiment plugin interface: wrap `PendulumAnalyzer` and `SlipDetector` as plugins (sensors, detector, analyzer, prompt template, record template).
