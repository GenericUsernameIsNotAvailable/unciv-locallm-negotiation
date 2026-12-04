#!/usr/bin/env python3
r"""
Inkscape Leader Portrait Generator (Placeholder Pack)
-----------------------------------------------------
Generates layered, Inkscape-editable 512x512 SVG portraits for 10 starter Civ V
leaders and batch-exports each one to leader-portraits/<Leader Name>/base.png
using Inkscape's command-line exporter.

Usage (from C:\dev\Unciv-master\Unciv-master):
    python generate_inkscape_portraits.py

If 'python' is not on your PATH, you can run it with Inkscape's bundled Python:
    & "C:\Program Files\Inkscape\bin\python.exe" .\generate_inkscape_portraits.py
"""

import os
import shutil
import subprocess

SIZE = 512

LEADERS = [
    {
        "name": "Augustus Caesar",
        "archetype": "laurel_toga",
        "bg_top": "#4a3829", "bg_bot": "#1c130d", "frame": "#d4a64a",
        "skin": "#dfb08c", "skin_sh": "#ba8360", "lip": "#b86b58",
        "hair": "#473325", "eye": "#4a3728",
        "outfit": "#ebe4d6", "outfit_sh": "#c8beaa", "accent": "#6e1d52", "trim": "#d8aa3c",
        "brow_tilt": 2,
    },
    {
        "name": "Elizabeth",
        "archetype": "tudor_crown",
        "bg_top": "#442622", "bg_bot": "#170c0c", "frame": "#e0b548",
        "skin": "#f0d3c2", "skin_sh": "#cfa48f", "lip": "#c65852",
        "hair": "#9b3d1a", "eye": "#4a635e",
        "outfit": "#6e1421", "outfit_sh": "#420911", "accent": "#f4efe6", "trim": "#e6bc47",
        "brow_tilt": -2,
    },
    {
        "name": "Gustavus Adolphus",
        "archetype": "cuirass_cavalier",
        "bg_top": "#2d3b4e", "bg_bot": "#111722", "frame": "#c9a853",
        "skin": "#e8bf9c", "skin_sh": "#c4936e", "lip": "#b9705c",
        "hair": "#9c7442", "eye": "#466882",
        "outfit": "#7e8a97", "outfit_sh": "#4d5661", "accent": "#1e4c9a", "trim": "#dfb244",
        "brow_tilt": 1,
    },
    {
        "name": "Attila",
        "archetype": "steppe_warlord",
        "bg_top": "#66341c", "bg_bot": "#1b0d07", "frame": "#b88a44",
        "skin": "#c9926b", "skin_sh": "#9d6844", "lip": "#9e5c4a",
        "hair": "#1f1a18", "eye": "#2d221c",
        "outfit": "#4d2f1c", "outfit_sh": "#2c190d", "accent": "#b9a892", "trim": "#c69648",
        "brow_tilt": 7,
    },
    {
        "name": "Oda Nobunaga",
        "archetype": "samurai_crest",
        "bg_top": "#4a2420", "bg_bot": "#160a0a", "frame": "#d4a23e",
        "skin": "#dfb58f", "skin_sh": "#b88962", "lip": "#b06856",
        "hair": "#1c191a", "eye": "#29201c",
        "outfit": "#252024", "outfit_sh": "#120f12", "accent": "#8c1a1e", "trim": "#dfb040",
        "brow_tilt": 6,
    },
    {
        "name": "Isabella",
        "archetype": "veil_tiara",
        "bg_top": "#523d26", "bg_bot": "#1d140c", "frame": "#dfb449",
        "skin": "#e8c2ab", "skin_sh": "#c4977d", "lip": "#bd625b",
        "hair": "#281c17", "eye": "#422c20",
        "outfit": "#691826", "outfit_sh": "#3e0c15", "accent": "#f2e8d0", "trim": "#e4b948",
        "brow_tilt": -1,
    },
    {
        "name": "Ramesses II",
        "archetype": "nemes_pharaoh",
        "bg_top": "#634523", "bg_bot": "#211508", "frame": "#e6b83e",
        "skin": "#c98b59", "skin_sh": "#9c6236", "lip": "#9c5942",
        "hair": "#1c4a94", "eye": "#261b14",
        "outfit": "#d9a738", "outfit_sh": "#9e711c", "accent": "#1e56a8", "trim": "#e8be4a",
        "brow_tilt": 1,
    },
    {
        "name": "Wu Zetian",
        "archetype": "phoenix_crown",
        "bg_top": "#57211d", "bg_bot": "#1b0908", "frame": "#e4b744",
        "skin": "#edd0bc", "skin_sh": "#c9a38b", "lip": "#c94c48",
        "hair": "#1b1718", "eye": "#2e201b",
        "outfit": "#961c1d", "outfit_sh": "#5e0e10", "accent": "#3f9c76", "trim": "#e8be48",
        "brow_tilt": -2,
    },
    {
        "name": "Napoleon",
        "archetype": "bicorne_coat",
        "bg_top": "#4c3b28", "bg_bot": "#18120c", "frame": "#d6aa42",
        "skin": "#e5be9e", "skin_sh": "#bf9270", "lip": "#b86d5c",
        "hair": "#36251a", "eye": "#4d616e",
        "outfit": "#1d2d52", "outfit_sh": "#101a33", "accent": "#b82424", "trim": "#e0b443",
        "brow_tilt": 3,
    },
    {
        "name": "Bismarck",
        "archetype": "statesman_coat",
        "bg_top": "#3e3126", "bg_bot": "#140f0b", "frame": "#c89f44",
        "skin": "#dfa988", "skin_sh": "#b87f5d", "lip": "#ad6656",
        "hair": "#dcd9d2", "eye": "#54646e",
        "outfit": "#252932", "outfit_sh": "#13161c", "accent": "#d8d4cc", "trim": "#d6ab42",
        "brow_tilt": 5,
    },
]


def resolve_output_root():
    cwd = os.path.abspath(os.getcwd())
    if os.path.isdir(os.path.join(cwd, "core")) and os.path.isdir(os.path.join(cwd, "tests")):
        return os.path.join(cwd, "leader-portraits")
    repo_candidate = r"C:\dev\Unciv-master\Unciv-master\leader-portraits"
    if os.path.isdir(os.path.dirname(repo_candidate)):
        return repo_candidate
    return os.path.join(cwd, "leader-portraits")


def find_inkscape():
    found = shutil.which("inkscape") or shutil.which("inkscape.exe")
    if found:
        return found
    candidates = [
        r"C:\Program Files\Inkscape\bin\inkscape.exe",
        r"C:\Program Files\Inkscape\inkscape.exe",
        r"C:\Program Files (x86)\Inkscape\bin\inkscape.exe",
        os.path.expandvars(r"%LOCALAPPDATA%\Programs\Inkscape\bin\inkscape.exe"),
    ]
    for path in candidates:
        if os.path.isfile(path):
            return path
    return None


def back_hair_svg(cfg):
    arch = cfg["archetype"]
    h = cfg["hair"]
    acc = cfg["accent"]
    tr = cfg["trim"]
    if arch == "tudor_crown":
        return f"""
        <ellipse cx="182" cy="215" rx="34" ry="52" fill="{h}" stroke="#1a120e" stroke-width="3"/>
        <ellipse cx="330" cy="215" rx="34" ry="52" fill="{h}" stroke="#1a120e" stroke-width="3"/>
        <path d="M 110 340 Q 256 270 402 340 Q 375 415 256 410 Q 137 415 110 340 Z"
              fill="{acc}" stroke="#b8ae9e" stroke-width="4"/>"""
    if arch == "cuirass_cavalier":
        return f"""
        <path d="M 168 185 C 145 255, 148 315, 168 345 L 344 345 C 364 315, 367 255, 344 185 Z"
              fill="{h}" stroke="#1a120e" stroke-width="3.5"/>"""
    if arch == "steppe_warlord":
        return f"""
        <path d="M 176 220 C 166 285, 166 345, 174 395" fill="none" stroke="{h}" stroke-width="18" stroke-linecap="round"/>
        <path d="M 336 220 C 346 285, 346 345, 338 395" fill="none" stroke="{h}" stroke-width="18" stroke-linecap="round"/>
        <path d="M 176 220 C 166 285, 166 345, 174 395" fill="none" stroke="#3a2f2a" stroke-width="6" stroke-dasharray="10 10"/>
        <path d="M 336 220 C 346 285, 346 345, 338 395" fill="none" stroke="#3a2f2a" stroke-width="6" stroke-dasharray="10 10"/>"""
    if arch == "veil_tiara":
        return f"""
        <path d="M 162 155 C 125 235, 108 355, 96 465 L 416 465 C 404 355, 387 235, 350 155 Q 256 105 162 155 Z"
              fill="{acc}" stroke="{tr}" stroke-width="5"/>"""
    if arch == "nemes_pharaoh":
        stripes = []
        for y in range(155, 395, 22):
            stripes.append(f'<line x1="115" y1="{y}" x2="397" y2="{y}" stroke="{h}" stroke-width="10"/>')
        return f"""
        <clipPath id="nemesClip">
            <path d="M 166 142 Q 256 96 346 142 L 404 328 L 352 405 L 336 330 L 176 330 L 160 405 L 108 328 Z"/>
        </clipPath>
        <path d="M 166 142 Q 256 96 346 142 L 404 328 L 352 405 L 336 330 L 176 330 L 160 405 L 108 328 Z"
              fill="{tr}" stroke="#1a120e" stroke-width="4"/>
        <g clip-path="url(#nemesClip)">{"".join(stripes)}</g>"""
    if arch == "phoenix_crown":
        return f"""
        <ellipse cx="256" cy="148" rx="92" ry="74" fill="{h}" stroke="#120e0e" stroke-width="3.5"/>
        <ellipse cx="182" cy="212" rx="34" ry="44" fill="{h}" stroke="#120e0e" stroke-width="3"/>
        <ellipse cx="330" cy="212" rx="34" ry="44" fill="{h}" stroke="#120e0e" stroke-width="3"/>"""
    return ""


def outfit_svg(cfg):
    arch = cfg["archetype"]
    o = cfg["outfit"]
    osh = cfg["outfit_sh"]
    acc = cfg["accent"]
    tr = cfg["trim"]
    base_torso = f"""
    <path d="M 68 512 C 74 415, 118 368, 198 352 L 314 352 C 394 368, 438 415, 444 512 Z"
          fill="url(#outfitGrad)" stroke="#1a120e" stroke-width="4"/>"""

    extra = ""
    if arch == "laurel_toga":
        extra = f"""
        <path d="M 176 355 Q 256 418 336 355 L 356 374 Q 256 446 156 374 Z" fill="{acc}" stroke="{tr}" stroke-width="3"/>
        <path d="M 332 356 L 388 380 L 298 512 L 238 512 Z" fill="{acc}" stroke="{tr}" stroke-width="3"/>"""
    elif arch == "tudor_crown":
        extra = f"""
        <path d="M 162 365 Q 256 408 350 365 L 368 512 L 144 512 Z" fill="{o}" stroke="{tr}" stroke-width="4"/>
        <rect x="234" y="422" width="44" height="44" rx="6" fill="{tr}" stroke="#1a120e" stroke-width="3"/>
        <circle cx="256" cy="444" r="11" fill="#9c1424"/>"""
    elif arch == "cuirass_cavalier":
        extra = f"""
        <path d="M 192 350 L 236 392 L 256 368 L 276 392 L 320 350 Z" fill="#f2eee6" stroke="#b8b0a0" stroke-width="2.5"/>
        <path d="M 326 356 L 382 384 L 266 512 L 204 512 Z" fill="{acc}" stroke="#10254a" stroke-width="3"/>
        <path d="M 105 405 Q 158 375 202 408" fill="none" stroke="{tr}" stroke-width="6"/>
        <path d="M 407 405 Q 354 375 310 408" fill="none" stroke="{tr}" stroke-width="6"/>"""
    elif arch == "steppe_warlord":
        extra = f"""
        <path d="M 118 395 Q 186 335 256 365 Q 326 335 394 395 Q 368 426 256 410 Q 144 426 118 395 Z"
              fill="{acc}" stroke="#4a3a2a" stroke-width="3.5"/>
        <circle cx="256" cy="458" r="34" fill="{tr}" stroke="#1a120e" stroke-width="3.5"/>"""
    elif arch == "samurai_crest":
        extra = f"""
        <path d="M 188 345 L 256 402 L 324 345 L 336 382 L 256 426 L 176 382 Z" fill="{acc}" stroke="{tr}" stroke-width="3.5"/>
        <rect x="172" y="424" width="168" height="22" rx="4" fill="{osh}" stroke="{tr}" stroke-width="3"/>
        <rect x="164" y="458" width="184" height="24" rx="4" fill="{acc}" stroke="{tr}" stroke-width="3"/>"""
    elif arch == "veil_tiara":
        extra = f"""
        <path d="M 196 346 L 316 346 L 304 404 L 208 404 Z" fill="{o}" stroke="{tr}" stroke-width="4"/>
        <path d="M 256 418 L 256 476 M 234 440 L 278 440" stroke="{tr}" stroke-width="8" stroke-linecap="round"/>"""
    elif arch == "nemes_pharaoh":
        extra = f"""
        <path d="M 142 384 Q 256 492 370 384 Q 354 468 256 498 Q 158 468 142 384 Z"
              fill="{tr}" stroke="#1a120e" stroke-width="3.5"/>
        <path d="M 166 406 Q 256 474 346 406" fill="none" stroke="{acc}" stroke-width="12"/>
        <circle cx="256" cy="442" r="14" fill="#c23624" stroke="#1a120e" stroke-width="2.5"/>"""
    elif arch == "phoenix_crown":
        extra = f"""
        <path d="M 184 348 L 256 432 L 328 348 L 348 372 L 256 468 L 164 372 Z" fill="{tr}" stroke="#1a120e" stroke-width="3"/>
        <path d="M 198 352 L 256 412 L 314 352" fill="none" stroke="{o}" stroke-width="10"/>"""
    elif arch == "bicorne_coat":
        extra = f"""
        <path d="M 196 344 L 316 344 L 306 392 L 206 392 Z" fill="{acc}" stroke="{tr}" stroke-width="4"/>
        <path d="M 206 392 L 256 512 L 306 392 Z" fill="#f0ece3" stroke="#1a120e" stroke-width="3"/>
        <ellipse cx="136" cy="388" rx="46" ry="20" fill="{tr}" stroke="#1a120e" stroke-width="3"/>
        <ellipse cx="376" cy="388" rx="46" ry="20" fill="{tr}" stroke="#1a120e" stroke-width="3"/>"""
    elif arch == "statesman_coat":
        extra = f"""
        <path d="M 198 346 L 314 346 L 308 396 L 204 396 Z" fill="{osh}" stroke="{tr}" stroke-width="3.5"/>
        <path d="M 256 418 L 268 446 L 256 474 L 244 446 Z M 228 446 L 256 434 L 284 446 L 256 458 Z"
              fill="#1b1d22" stroke="#e4e2dc" stroke-width="3"/>"""
    return base_torso + extra


def hair_and_regalia_svg(cfg):
    arch = cfg["archetype"]
    h = cfg["hair"]
    tr = cfg["trim"]
    acc = cfg["accent"]

    if arch == "laurel_toga":
        leaves = []
        for angle, x, y in [(-35, 198, 134), (-18, 224, 122), (18, 288, 122), (35, 314, 134), (-52, 180, 156), (52, 332, 156)]:
            leaves.append(f'<ellipse cx="{x}" cy="{y}" rx="18" ry="8" transform="rotate({angle} {x} {y})" fill="{tr}" stroke="#593f10" stroke-width="2"/>')
        return f"""
        <path d="M 176 196 C 176 132, 336 132, 336 196 C 318 166, 194 166, 176 196 Z"
              fill="{h}" stroke="#1a120e" stroke-width="3"/>
        {"".join(leaves)}"""

    if arch == "tudor_crown":
        return f"""
        <path d="M 182 192 C 186 136, 326 136, 330 192 C 306 164, 206 164, 182 192 Z"
              fill="{h}" stroke="#1a120e" stroke-width="3"/>
        <path d="M 192 146 L 204 94 L 236 122 L 256 84 L 276 122 L 308 94 L 320 146 Z"
              fill="{tr}" stroke="#1a120e" stroke-width="3.5"/>
        <circle cx="256" cy="126" r="8" fill="#a61626" stroke="#1a120e" stroke-width="2"/>"""

    if arch == "cuirass_cavalier":
        return f"""
        <path d="M 174 196 C 172 126, 340 126, 338 196 C 314 156, 266 154, 256 168 C 246 154, 198 156, 174 196 Z"
              fill="{h}" stroke="#1a120e" stroke-width="3"/>
        <path d="M 218 278 Q 238 266 256 274 Q 274 266 294 278 Q 274 286 256 280 Q 238 286 218 278 Z"
              fill="{h}" stroke="#1a120e" stroke-width="2"/>
        <path d="M 238 302 L 256 342 L 274 302 Q 256 310 238 302 Z" fill="{h}" stroke="#1a120e" stroke-width="2.5"/>"""

    if arch == "steppe_warlord":
        return f"""
        <path d="M 178 196 C 180 124, 332 124, 334 196 C 312 162, 200 162, 178 196 Z"
              fill="{h}" stroke="#0d0a08" stroke-width="3.5"/>
        <path d="M 192 270 C 194 338, 232 362, 256 362 C 280 362, 318 338, 320 270 C 304 306, 280 318, 256 318 C 232 318, 208 306, 192 270 Z"
              fill="{h}" stroke="#0d0a08" stroke-width="3"/>
        <path d="M 214 276 Q 256 260 298 276 Q 282 288 256 282 Q 230 288 214 276 Z" fill="{h}"/>"""

    if arch == "samurai_crest":
        return f"""
        <path d="M 176 208 C 176 152, 204 140, 212 174 C 198 182, 190 198, 176 208 Z" fill="{h}"/>
        <path d="M 336 208 C 336 152, 308 140, 300 174 C 314 182, 322 198, 336 208 Z" fill="{h}"/>
        <ellipse cx="256" cy="112" rx="22" ry="26" fill="{h}" stroke="#0e0c0c" stroke-width="3"/>
        <rect x="242" y="128" width="28" height="8" rx="3" fill="{tr}"/>
        <path d="M 218 278 Q 256 264 294 278 Q 276 288 256 282 Q 236 288 218 278 Z" fill="{h}"/>
        <path d="M 232 308 L 256 346 L 280 308 Q 256 316 232 308 Z" fill="{h}"/>"""

    if arch == "veil_tiara":
        return f"""
        <path d="M 184 196 C 190 144, 322 144, 328 196 C 304 166, 208 166, 184 196 Z" fill="{h}"/>
        <path d="M 196 152 L 214 108 L 238 130 L 256 94 L 274 130 L 298 108 L 316 152 Z"
              fill="{tr}" stroke="#1a120e" stroke-width="3"/>
        <circle cx="256" cy="130" r="7" fill="#9c1424"/>"""

    if arch == "nemes_pharaoh":
        return f"""
        <path d="M 174 190 Q 256 152 338 190 L 336 164 Q 256 128 176 164 Z" fill="{tr}" stroke="#1a120e" stroke-width="3"/>
        <path d="M 244 156 C 240 120, 272 120, 268 156 Z" fill="{tr}" stroke="#1a120e" stroke-width="3"/>
        <path d="M 238 318 L 246 392 L 266 392 L 274 318 Z" fill="{h}" stroke="{tr}" stroke-width="3.5"/>"""

    if arch == "phoenix_crown":
        return f"""
        <path d="M 186 198 C 192 148, 320 148, 326 198 C 302 168, 210 168, 186 198 Z" fill="{h}"/>
        <path d="M 206 146 L 222 98 L 256 120 L 290 98 L 306 146 Z" fill="{tr}" stroke="#1a120e" stroke-width="3"/>
        <circle cx="256" cy="126" r="10" fill="{acc}" stroke="#1a120e" stroke-width="2.5"/>
        <line x1="176" y1="154" x2="152" y2="262" stroke="{tr}" stroke-width="4"/>
        <line x1="336" y1="154" x2="360" y2="262" stroke="{tr}" stroke-width="4"/>
        <circle cx="152" cy="264" r="6" fill="{acc}"/>
        <circle cx="360" cy="264" r="6" fill="{acc}"/>"""

    if arch == "bicorne_coat":
        return f"""
        <path d="M 182 194 C 192 162, 320 162, 330 194 Z" fill="{h}"/>
        <path d="M 104 196 C 122 104, 184 62, 256 62 C 328 62, 390 104, 408 196 Q 256 164 104 196 Z"
              fill="#171b24" stroke="#0b0d12" stroke-width="4"/>
        <circle cx="304" cy="116" r="22" fill="#c92a2a" stroke="#1a120e" stroke-width="2.5"/>
        <circle cx="304" cy="116" r="14" fill="#f0ece3"/>
        <circle cx="304" cy="116" r="7" fill="#1e4696"/>"""

    if arch == "statesman_coat":
        return f"""
        <path d="M 178 188 C 180 112, 332 112, 334 188 Q 256 168 178 188 Z"
              fill="#22252c" stroke="#0d0f14" stroke-width="4"/>
        <rect x="176" y="168" width="160" height="14" rx="4" fill="{tr}" stroke="#1a120e" stroke-width="2.5"/>
        <path d="M 244 118 L 256 44 L 268 118 Z" fill="#b8bcc4" stroke="#1a120e" stroke-width="3"/>
        <path d="M 200 282 Q 228 262 256 276 Q 284 262 312 282 Q 294 304 256 292 Q 218 304 200 282 Z"
              fill="{h}" stroke="#8c887e" stroke-width="2.5"/>"""

    return ""


def build_svg(cfg):
    tilt = cfg["brow_tilt"]
    return f"""<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg"
     xmlns:inkscape="http://www.inkscape.org/namespaces/inkscape"
     width="{SIZE}" height="{SIZE}" viewBox="0 0 {SIZE} {SIZE}">
  <defs>
    <radialGradient id="bgGrad" cx="50%" cy="38%" r="68%">
      <stop offset="0%" stop-color="{cfg["bg_top"]}"/>
      <stop offset="100%" stop-color="{cfg["bg_bot"]}"/>
    </radialGradient>
    <linearGradient id="skinGrad" x1="25%" y1="15%" x2="80%" y2="90%">
      <stop offset="0%" stop-color="{cfg["skin"]}"/>
      <stop offset="100%" stop-color="{cfg["skin_sh"]}"/>
    </linearGradient>
    <linearGradient id="outfitGrad" x1="20%" y1="0%" x2="80%" y2="100%">
      <stop offset="0%" stop-color="{cfg["outfit"]}"/>
      <stop offset="100%" stop-color="{cfg["outfit_sh"]}"/>
    </linearGradient>
  </defs>

  <g inkscape:groupmode="layer" inkscape:label="1_Background">
    <rect width="{SIZE}" height="{SIZE}" fill="url(#bgGrad)"/>
    <circle cx="256" cy="218" r="158" fill="#ffffff" fill-opacity="0.06"/>
  </g>

  <g inkscape:groupmode="layer" inkscape:label="2_Back_Hair_and_Veil">
    {back_hair_svg(cfg)}
  </g>

  <g inkscape:groupmode="layer" inkscape:label="3_Shoulders_and_Outfit">
    {outfit_svg(cfg)}
  </g>

  <g inkscape:groupmode="layer" inkscape:label="4_Neck_and_Head">
    <path d="M 218 308 L 294 308 L 302 368 Q 256 386 210 368 Z"
          fill="{cfg["skin_sh"]}" stroke="#1a120e" stroke-width="3.5"/>
    <ellipse cx="176" cy="236" rx="14" ry="26" fill="{cfg["skin_sh"]}" stroke="#1a120e" stroke-width="3"/>
    <ellipse cx="336" cy="236" rx="14" ry="26" fill="{cfg["skin_sh"]}" stroke="#1a120e" stroke-width="3"/>
    <path d="M 180 218 C 180 144, 332 144, 332 218 C 332 288, 294 334, 256 334 C 218 334, 180 288, 180 218 Z"
          fill="url(#skinGrad)" stroke="#1a120e" stroke-width="4"/>
  </g>

  <g inkscape:groupmode="layer" inkscape:label="5_Facial_Features">
    <!-- Eyes -->
    <ellipse cx="222" cy="224" rx="18" ry="10" fill="#f7f4ee" stroke="#1a120e" stroke-width="2.5"/>
    <ellipse cx="290" cy="224" rx="18" ry="10" fill="#f7f4ee" stroke="#1a120e" stroke-width="2.5"/>
    <circle cx="223" cy="224" r="8" fill="{cfg["eye"]}"/>
    <circle cx="291" cy="224" r="8" fill="{cfg["eye"]}"/>
    <circle cx="223" cy="224" r="4" fill="#121010"/>
    <circle cx="291" cy="224" r="4" fill="#121010"/>
    <circle cx="226" cy="221" r="2.2" fill="#ffffff"/>
    <circle cx="294" cy="221" r="2.2" fill="#ffffff"/>

    <!-- Eyebrows -->
    <path d="M 200 {206 - tilt} Q 222 {196 - tilt} 242 {204 + tilt}"
          fill="none" stroke="{cfg["hair"]}" stroke-width="6.5" stroke-linecap="round"/>
    <path d="M 270 {204 + tilt} Q 290 {196 - tilt} 312 {206 - tilt}"
          fill="none" stroke="{cfg["hair"]}" stroke-width="6.5" stroke-linecap="round"/>

    <!-- Nose -->
    <path d="M 256 218 L 252 254 Q 256 260 264 254"
          fill="none" stroke="#6e4430" stroke-width="3.2" stroke-linecap="round"/>

    <!-- Mouth (gently closed for LeaderPortraitActor lip-sync overlay) -->
    <path d="M 232 284 Q 256 278 280 284 Q 256 293 232 284 Z"
          fill="{cfg["lip"]}" stroke="#5c2c24" stroke-width="2"/>
    <path d="M 231 284 Q 256 286 281 284" fill="none" stroke="#47201a" stroke-width="2.2" stroke-linecap="round"/>
  </g>

  <g inkscape:groupmode="layer" inkscape:label="6_Hair_Beard_and_Headgear">
    {hair_and_regalia_svg(cfg)}
  </g>

  <g inkscape:groupmode="layer" inkscape:label="7_Portrait_Frame">
    <rect x="6" y="6" width="{SIZE - 12}" height="{SIZE - 12}" rx="12"
          fill="none" stroke="{cfg["frame"]}" stroke-width="6" stroke-opacity="0.72"/>
  </g>
</svg>
"""


def main():
    output_root = resolve_output_root()
    os.makedirs(output_root, exist_ok=True)
    inkscape = find_inkscape()

    if not inkscape:
        print("Inkscape executable was not found automatically.")
        print("SVGs will still be generated; install Inkscape or add inkscape.exe to PATH to export PNGs.")

    for cfg in LEADERS:
        leader_dir = os.path.join(output_root, cfg["name"])
        os.makedirs(leader_dir, exist_ok=True)

        svg_path = os.path.join(leader_dir, "portrait.svg")
        png_path = os.path.join(leader_dir, "base.png")

        with open(svg_path, "w", encoding="utf-8") as f:
            f.write(build_svg(cfg))

        if inkscape:
            cmd = [
                inkscape,
                svg_path,
                "--export-type=png",
                f"--export-filename={png_path}",
                f"--export-width={SIZE}",
                f"--export-height={SIZE}",
            ]
            subprocess.run(cmd, check=True)
            print(f"Exported: {png_path}")
        else:
            print(f"Created SVG: {svg_path}")


if __name__ == "__main__":
    main()
