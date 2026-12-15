# LabPulse

### A physics lab in your pocket, guided by on-device AI

**iQOO Builders Cup – India Edition · Track: Smart Education**

---

## TL;DR

LabPulse turns a student's phone into an **AI physics lab partner**. The phone's own sensors become the lab apparatus, plain code calculates the results, and an on-device AI guides the student, decides what to do next, explains their result, and runs a viva in **English or Hindi**. It produces a complete lab record and works **fully offline**, with no data leaving the phone.

It is built for the roughly **1.25 lakh Indian secondary schools that have no science lab**, where students still have to clear board physics practicals worth 30 marks.

---

## Try the prototype (Android)

**Install on a phone:** open **[github.com/NarasimhaSaladi/labpulse/releases/latest](https://github.com/NarasimhaSaladi/labpulse/releases/latest)** in Chrome on the phone, tap **LabPulse.apk**, allow "Install unknown apps" for Chrome once, then tap Install. Every push to `main` is tested and published here automatically; only the latest version is kept.

Direct link (never changes): `https://github.com/NarasimhaSaladi/labpulse/releases/latest/download/LabPulse.apk`

- What's built: pendulum (gyroscope) and friction (accelerometer) experiments, hands-free auto start/stop, on-device AI bench (Qwen3.5 / Gemma, LiteRT-LM or MediaPipe), one-time model download, and a **PDF lab record** whose AI discussion is schema-checked JSON.
- Building, testing and the release flow: **[BUILD.md](BUILD.md)**
- Full walkthrough (every sensor, what happens after you tap the APK): **[docs/LabPulse_Guide.html](docs/LabPulse_Guide.html)**

---

## App preview

> Concept UI for the LabPulse prototype. Numbers on the screens are illustrative examples, not measured results. Screens are generated from [design/screens.html](design/screens.html).

![LabPulse app screens](design/screens/overview.png)

| | | | | |
|:---:|:---:|:---:|:---:|:---:|
| <img src="design/screens/screen-01.png" width="160" alt="Home"> | <img src="design/screens/screen-02.png" width="160" alt="Setup in Hindi"> | <img src="design/screens/screen-03.png" width="160" alt="Predict"> | <img src="design/screens/screen-04.png" width="160" alt="Measure"> | <img src="design/screens/screen-05.png" width="160" alt="Results"> |
| **Home**<br>Practicals, English / हिंदी, offline | **Guided setup**<br>Spoken steps with Done, Repeat, Back | **Predict first**<br>Commit to a prediction before measuring | **Measure hands-free**<br>Gyroscope recording, auto start and stop | **Results**<br>g, error and L–T² graph, computed by code |
| <img src="design/screens/screen-06.png" width="160" alt="AI lab partner"> | <img src="design/screens/screen-07.png" width="160" alt="Viva"> | <img src="design/screens/screen-08.png" width="160" alt="Lab record"> | <img src="design/screens/screen-09.png" width="160" alt="Friction"> | <img src="design/screens/screen-10.png" width="160" alt="Performance"> |
| **AI lab partner**<br>Validated tool call, explanation, action log | **Viva practice**<br>Spoken or typed answers, graded on key points | **Lab record**<br>PDF built from the measurements | **Friction on a slope**<br>Tilt angle at slip → μ = tan θ | **Performance**<br>Tokens/sec, TTFT, battery, thermal, model switching |

---

## 1. The problem

Hands-on experiments are the heart of physics learning, and India's board exams test them directly. Many students never get to do them.

- According to UDISE+ 2025-26, only **1,70,256 of 2,95,698** schools with secondary sections (**57.6%**) have an integrated science lab, which leaves roughly **1.25 lakh schools without one** ([source](https://educationforallinindia.com/integrated-science-laboratories-in-secondary-schools-in-india-udise-2025-26/)).
- Among **government** schools, only **52.2%** have a lab (government-aided 64.2%, private unaided 62.2%). In some states the gap is wider; in Assam only 46.6% of secondary schools have one.
- CBSE Class 11 and 12 physics practicals carry **30 marks**: two experiments (7 + 7), the practical record (5), an activity (3), an investigatory project (3) and a **viva (5)** ([CBSE physics curriculum](https://www.cbseacademic.nic.in/web_material/CurriculumMain26/SrSec/Physics_SrSec_2025-26.pdf)).

Without a lab, and often without a dedicated physics teacher, these students can't practise experiments, arrive at the viva unprepared, and learn physics only from the textbook. NEP 2020 calls for science that is learned by doing; for these students, that isn't happening yet.

## 2. Who has this problem

- **Primary users:** Class 11–12 physics students (CBSE and state boards that follow NCERT) in schools without labs, especially rural and government schools. Many study in Hindi-medium classrooms and have unreliable internet.
- **Secondary users:** their teachers, who need a way to give students real practical experience and records based on real measurements.

What these students *do* have is a smartphone, and a modern smartphone is packed with precise physics sensors.

## 3. What LabPulse does: the student journey

```mermaid
flowchart LR
    A[Choose language<br/>and practical] --> B[Spoken setup<br/>step by step]
    B --> C[Predict<br/>the result]
    C --> D[Measure hands-free<br/>with phone sensors]
    D --> E[Results computed<br/>by code + graph]
    E --> F[AI lab partner<br/>decides and explains]
    F --> G[Viva practice<br/>graded on key points]
    G --> H[Lab record PDF]
    F -- "repeat a bad trial" --> D
```

1. **Choose** English or Hindi and a board practical. Physics terms stay in English, as they are in exams.
2. **Set up**, guided by spoken, step-by-step instructions written by our team, with the text on screen too. A **Done** button moves to the next step, **Repeat** replays an instruction, **Back** returns to the previous step, and a progress bar shows "Step 3 of 7".
3. **Predict** the result before measuring (for example, "Does a longer string swing faster or slower?").
4. **Measure hands-free.** The phone *is* the apparatus. Recording starts and stops automatically when motion begins and ends, so there's no need for a second device or for the student to touch the screen mid-experiment.
5. **Get results.** Plain code calculates every value, draws the graph and computes the percentage error. **Data-quality warnings** flag bad trials, such as a swing that's too large or a phone that wobbled, and suggest repeating them.
6. **Talk to the AI lab partner.** It decides what to do next ("Repeat trial 3: your swing angle was too large") and explains the student's *own* result, comparing it with their prediction.
7. **Practise the viva.** The AI picks 4–5 questions from a curated bank of 10–15 standard viva questions per experiment, adds 1–2 questions about the student's own data, accepts spoken or typed answers, and grades each answer against stored key points with feedback.
8. **Export the lab record** as a PDF: aim, apparatus, observation table, graph, calculation, result, error analysis, precautions and a viva summary.

## 4. What the phone does

| Phone capability | How LabPulse uses it |
|---|---|
| **Gyroscope** | Records the swing of the pendulum (the phone is the bob) to find the period and *g* |
| **Accelerometer** | Reads the tilt angle of a slope at the moment the phone starts to slide; detects motion for automatic start/stop |
| **Speaker + offline text-to-speech** | Reads setup instructions and viva questions aloud in English or Hindi |
| **Microphone + on-device speech recognition** | Lets students answer viva questions by voice (typing is always available) |
| **On-device AI** | A quantised small language model runs entirely on the phone; nothing is sent to a server |
| **Battery and thermal readings** | The app switches between a larger and a smaller model based on battery level and temperature, and loads the model only when it's needed |
| **Storage** | Saves trials and generates the PDF lab record locally |

LabPulse works in **airplane mode**. A live overlay and a Performance page show tokens per second, time to first token, projected battery use per hour and thermal status, so the on-device performance is visible, not just claimed.

## 5. How the AI works

LabPulse follows one design rule:

> **AI decides and explains. Code calculates and gives the setup steps.**

```mermaid
flowchart TB
    S[Phone sensors<br/>gyroscope · accelerometer] --> P[Signal processing<br/>deterministic code]
    P --> F[Experiment fact sheet<br/>values · errors · warnings]
    F --> AI[On-device language model<br/>bounded agent]
    AI -- "tool call" --> V{Validated<br/>by code?}
    V -- yes --> ACT[Action: repeat trial ·<br/>next viva question ·<br/>explanation]
    V -- no --> FB[Scripted fallback]
    ACT --> LOG[Visible action log]
    FB --> LOG
    AI --> TTS[Speech in English / Hindi]
```

- **Every number comes from code.** Small language models are unreliable at arithmetic and at reading raw sensor signals, so plain, deterministic code computes every value. Results are always correct and repeatable.
- **The AI only sees verified results.** Code packages the computed values, errors and warnings into a structured *experiment fact sheet*. The AI's explanations are therefore grounded in the student's real measurements rather than guesses.
- **The AI is a bounded agent.** It calls a small set of tools at a few decision points: whether to repeat a trial or move on, which viva question to ask next based on earlier answers, and a short guided explanation that leads the student with questions.
- **Every AI action is checked and logged.** Code validates each tool call against a schema. If the output is invalid, the app falls back to a scripted flow, so the experience never breaks. Every decision appears in an on-screen action log.
- **Setup and safety instructions are pre-written,** not generated, so they are always accurate.
- **Model:** a quantised ~2B-parameter open model running through an on-device runtime such as Google's LiteRT-LM (for example, Gemma 4 E2B as the larger tier, paired with a much smaller model for low-battery or high-temperature conditions). We will confirm the final choice during the prototype week, based on Hindi quality and the reliability of structured output.

## 6. Experiments

**In the prototype**

| Experiment | Syllabus link | Sensor | What the student gets |
|---|---|---|---|
| **Simple pendulum** | CBSE Class 11, Section A, Experiment 7 | Gyroscope | Period, *g*, length vs period² graph, effective length of the seconds pendulum |
| **Friction on an inclined surface** | Linked to CBSE Class 11, Section A, Experiment 9 (limiting friction) | Accelerometer | Coefficient of static friction by the angle-of-repose method (μ = tan θ), comparing surfaces |

For the pendulum, the phone hangs in a pouch on a string, and the app automatically corrects the length to the phone's centre. For friction, the phone rests on a book or board that the student tilts slowly. LabPulse uses the angle-of-repose method rather than the pulley-and-weights setup in the lab manual, and says so clearly in the record.

**Planned next**

- Speed of sound with a resonance tube, and string frequency with a sonometer (Class 11, Section B), using the mic and speaker
- Light intensity versus distance (Class 12, Section B, Activity 3), using the ambient light sensor
- Projectile range versus angle (Class 11, Section A, Activity 5), using camera tracking

LabPulse is designed for **practice and exam preparation**. It helps students without labs learn and rehearse, and does not replace the official board practical exam.

## 7. Why it's new

Phones have been used as physics sensors for years. Free apps like [phyphox](https://phyphox.org) from RWTH Aachen University ([paper](https://arxiv.org/abs/1804.06239)) **measure and calculate, but they don't guide, explain or assess**. When the phone is part of the experiment, phyphox relies on remote control from a second device on the same network. LabPulse instead guides the student by voice and runs hands-free on a single phone.

Researchers have begun combining smartphone experiments with AI (for example, [Kuhn et al., 2025, "AI-supported Mini-Labs"](https://arxiv.org/abs/2508.16320)), and offline AI tutors exist for Indian students. But tutors don't take measurements, and sensor apps don't teach.

**LabPulse's novelty is the combination:** fully on-device AI, explanations grounded in real sensor measurements, alignment to Indian board practicals and the viva, and Hindi support.

| Capability | phyphox | Typical cloud AI tutor | **LabPulse** |
|---|:---:|:---:|:---:|
| Measures with phone sensors | ✅ | — | ✅ |
| Works fully offline | ✅ | — | ✅ |
| Hands-free on a single phone, guided by voice | — | — | ✅ |
| Explains the student's own result | — | — | ✅ |
| Viva practice with grading | — | — | ✅ |
| Automatic lab record | — | — | ✅ |
| Aligned to CBSE / NCERT practicals | — | — | ✅ |
| Hindi voice guidance | — | — | ✅ |

## 8. Feasibility

Every building block of LabPulse already works on today's phones:

- **Phone-as-pendulum is an established method.** Physics educators routinely hang a phone on a string and use its gyroscope to measure the swing; phyphox's own pendulum experiment computes *g* from the period and length.
- **On-device language models are production-ready on Android.** Google's LiteRT-LM runs Gemma 4 E2B on Android at around 52 tokens per second on a flagship phone's GPU, and supports on-device function calling ([Google Developers Blog](https://developers.googleblog.com/en/blazing-fast-on-device-genai-with-litert-lm/)).
- **Offline speech is built into Android.** Android offers on-device speech recognition (`createOnDeviceSpeechRecognizer`, API 31+) and offline text-to-speech voices, including Hindi.

**Engineered to be built in days and extended quickly**

- **Experiment plug-ins:** each experiment defines its sensors, motion detector, calculations, prompts and record template, so adding a new practical doesn't touch the core.
- **Swappable model runtime:** CPU, GPU and NPU backends sit behind one interface.
- **Replay mode:** recorded sensor traces let us test the full pipeline repeatedly and demo reliably.
- **One-command build and install** to the phone.

**Prototype build plan (16–20 December)**

| Day | Milestone |
|---|---|
| 1 | Language model running on the phone with measured tokens/sec; raw gyroscope data streaming |
| 2 | Pendulum pipeline (swing detection → period → *g* → graph) and automatic start/stop |
| 3 | AI explanations, viva, text-to-speech |
| 4 | Friction experiment, lab record PDF, model switching, performance metrics |
| 5 | Polish, testing with recorded traces, demo video |

## 9. Impact

- **Access:** students in roughly 1.25 lakh lab-less schools can do real, hands-on experiments with a device many families already own.
- **Exam readiness:** LabPulse targets the practical-exam components students lose most without a lab and a teacher: the viva and the practical record, together 10 of 30 marks.
- **Understanding, not memorisation:** the predict → measure → explain → viva loop makes students confront their own data and reasoning.
- **Inclusion:** fully offline, so there is no data cost and it works with poor connectivity; Hindi support for Hindi-medium students; a smaller model tier for more affordable phones.
- **Privacy:** no student data leaves the device.
- **Measurable learning:** each session records the student's prediction and their viva score, so learning gains can be tracked in the app.

## 10. Business model

- **Free for students.**
- **Annual licences** for schools and coaching institutes, including teacher features.
- **Government partnerships** through state education departments and Samagra Shiksha.
- **CSR funding** to bring LabPulse to government schools.
- **Very low cost to serve:** because the AI runs on the student's phone, there are no per-student cloud AI costs, so LabPulse can scale to millions of students cheaply.

## 11. Roadmap

| Stage | Scope |
|---|---|
| **Prototype** (20 Dec) | Pendulum and friction experiments, English and Hindi, AI explanations, viva, lab record PDF, model switching, performance metrics |
| **Finale on the iQOO 16** (26–27 Dec) | Sound and light experiments, camera-based projectile tracking and setup check, Kannada, NPU acceleration, voice "done" commands |
| **Beyond** | Teacher mode that collects results from a whole class, more CBSE and state-board practicals, experiments with everyday household objects, a multi-school experiment using NavIC, India's satellite navigation system |

## 12. How LabPulse meets the Round 1 criteria

| Criterion | LabPulse |
|---|---|
| **Innovation** | An on-device AI lab partner that measures with real sensors, decides, explains and assesses, aligned to Indian board practicals and the viva, in Hindi |
| **Mobile relevance** | The phone *is* the apparatus (gyroscope, accelerometer), with on-device AI, offline speech, and battery- and temperature-aware model switching. No phone, no LabPulse |
| **Feasibility** | Built on proven pieces (phone sensor physics, LiteRT-LM on Android, Android offline speech), with a tightly scoped two-experiment prototype and a plug-in design for growth |
| **Real-world impact** | Hands-on physics for students in ~1.25 lakh lab-less schools, preparation for 30-mark board practicals, offline, private and in their language |
