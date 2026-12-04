# Unciv-LLM Leader Portrait & Lip-Sync Modding Guide (`v1.4.1`)

Unciv-LLM supports **animated, talking leader portraits** loaded directly from loose image files on disk — **no texture-atlas recompilation or APK rebuild required**.

---

## 1. Where Portrait Packs Live

Open **Settings -> AI Models -> Performance & Reply Tuning** to see your device's exact `leader-portraits/` path:

- **Desktop:** `<Unciv data folder>/leader-portraits/<Leader Name>/` (or `./leader-portraits/<Leader Name>/` beside the jar)
- **Android:** `/Android/data/com.unciv.app/files/leader-portraits/<Leader Name>/`
- **iOS:** `<App Container>/Application Support/leader-portraits/<Leader Name>/`

Folder names match either the **leader name** (e.g. `Augustus Caesar`, `Elizabeth`, `Gustavus Adolphus`) or the **civilisation name** (e.g. `Rome`, `England`, `Sweden`) case-insensitively.

---

## 2. Two Ways to Create a Talking Leader Portrait

### Option A — Quickest Path (1 Image + `face.json`)
Drop a front-facing, square (`512x512` recommended) portrait into:

```text
leader-portraits/
  Augustus Caesar/
    base.png        (or base.jpg — eyes open, mouth gently closed)
    face.json       (optional landmark calibration)
```

When no separate mouth/eye PNGs are present, `LeaderPortraitActor` automatically animates:
- Subtle idle breathing (`~4.0s` cycle),
- Natural eyelid blinks every 3–5 seconds over `leftEyeX/Y` and `rightEyeX/Y`,
- Smooth 18–20 Hz moving lips over `mouthX/Y` driven by live TTS audio RMS (Phase 2) or LLM token streaming (Phase 1),
- A crisp diplomatic mood border (gold = pleased, amber = stern, cyan = sceptical, crimson = furious).

### Option B — Pro Same-Canvas Layered Pack (Hand-Painted / Civ-Quality)
For the highest visual polish, paint the eyelids and mouth shapes on separate layers over `base.png` in Photoshop, GIMP, Krita, or Procreate and export each layer at the **exact same `512x512` RGBA canvas size**:

```text
leader-portraits/
  Elizabeth/
    base.png            (Required: full painted portrait, eyes open, mouth closed)
    eyes_blink.png      (Transparent everywhere except closed eyelids)
    mouth_slight.png    (Transparent everywhere except slightly parted lips)
    mouth_ah.png        (Transparent everywhere except open "ah" mouth)
    mouth_oh.png        (Transparent everywhere except rounded "oh" mouth)
    mouth_ee.png        (Transparent everywhere except narrow "ee" smile/vowel)
    expr_pleased.png    (Optional: warm brow/cheek overlay when Friend/Ally)
    expr_stern.png      (Optional: furrowed brow overlay when Guarded/Enemy)
    expr_sceptical.png  (Optional: raised brow overlay on bluffs / failed persuasion)
    expr_furious.png    (Optional: angry brow overlay at war / after betrayal)
```

Because every PNG shares the same `512x512` canvas, **alignment is pixel-perfect automatically** — no coordinate maths needed.

### Auto-Generating Transparent Layers From `base.jpg` + `face.json`
If you want pre-rendered transparent overlay PNGs from single portraits, run:
```bat
python tools/build_portrait_layers.py leader-portraits
```
This normalises each leader's image to `512x512` `base.png` and generates `eyes_blink.png`, `mouth_slight.png`, `mouth_ah.png`, `mouth_oh.png`, and `mouth_ee.png` automatically.
