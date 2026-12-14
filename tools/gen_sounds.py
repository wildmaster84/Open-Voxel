"""Placeholder sound generator for the Open-Voxel sound system.

Synthesizes simple noise/thump bursts as FLAC into
engine/src/main/resources/sounds/flac/ — placeholders to be replaced with
real recordings. Regenerate with:  python tools/gen_sounds.py

Requires: pip install soundfile numpy
"""
import numpy as np
import soundfile as sf
import os

SR = 22050
OUT = os.path.join(os.path.dirname(__file__), "..", "engine", "src", "main",
                   "resources", "sounds", "flac")
os.makedirs(OUT, exist_ok=True)
rng = np.random.default_rng(42)


def env(n, attack=0.005, decay=None):
    """Attack/decay envelope in samples."""
    t = np.arange(n) / SR
    e = np.minimum(t / max(attack, 1e-6), 1.0)
    if decay:
        e *= np.exp(-t / decay)
    return e


def lowpass(x, cutoff, passes=2):
    """Simple one-pole IIR lowpass, applied `passes` times."""
    a = np.exp(-2 * np.pi * cutoff / SR)
    for _ in range(passes):
        y = np.empty_like(x)
        acc = 0.0
        for i in range(len(x)):
            acc = a * acc + (1 - a) * x[i]
            y[i] = acc
        x = y
    return x


def highpass(x, cutoff):
    return x - lowpass(x, cutoff, passes=1)


def noise_burst(dur, cutoff, decay, gain=0.5, attack=0.004):
    n = int(dur * SR)
    return (lowpass(rng.standard_normal(n), cutoff) * env(n, attack, decay) * gain)


def thump(freq, dur, decay, gain=0.4):
    n = int(dur * SR)
    t = np.arange(n) / SR
    return np.sin(2 * np.pi * freq * t * (1 - 0.3 * t / dur)) * env(n, 0.002, decay) * gain


def crunch(dur, cutoff, bursts, decay, gain=0.5):
    """Several staggered noise bursts (break/dig feel)."""
    n = int(dur * SR)
    out = np.zeros(n)
    for i in range(bursts):
        start = int(i * (n / bursts) * rng.uniform(0.7, 1.0))
        b = noise_burst(dur / bursts * 1.6, cutoff, decay, gain * rng.uniform(0.7, 1.0))
        end = min(n, start + len(b))
        out[start:end] += b[: end - start]
    return out


def write(name, data):
    data = np.clip(data, -1, 1)
    sf.write(os.path.join(OUT, name + ".flac"), data, SR, subtype="PCM_16")
    print("wrote", name)


# ---- materials: (group, step cutoff Hz, step decay, break cutoff, hardness) ----
MATERIALS = {
    "stone":  dict(step=700,  sdecay=0.03, bcut=900,  thump=140),
    "dirt":   dict(step=500,  sdecay=0.04, bcut=600,  thump=90),
    "grass":  dict(step=1200, sdecay=0.035, bcut=1000, thump=None),
    "sand":   dict(step=2000, sdecay=0.05, bcut=1600, thump=None),
    "gravel": dict(step=900,  sdecay=0.035, bcut=1100, thump=110),
    "snow":   dict(step=800,  sdecay=0.045, bcut=700,  thump=None),
    "wood":   dict(step=800,  sdecay=0.03, bcut=1000, thump=180),
    "glass":  dict(step=2500, sdecay=0.02, bcut=3500, thump=None),
}

for group, m in MATERIALS.items():
    # steps: 2 short soft variants
    for v in (1, 2):
        d = noise_burst(0.09, m["step"], m["sdecay"], gain=0.32)
        if m["thump"]:
            d = d + thump(m["thump"], 0.09, 0.03, gain=0.10)
        write(f"{group}_step{v}", d)
    # break: crunchy multi-burst
    d = crunch(0.18, m["bcut"], 4, 0.05, gain=0.55)
    if m["thump"]:
        d = d + thump(m["thump"], 0.18, 0.05, gain=0.22)
    write(f"{group}_break", d)
    # place: single firm burst
    d = noise_burst(0.11, m["bcut"], 0.04, gain=0.45)
    if m["thump"]:
        d = d + thump(m["thump"], 0.11, 0.04, gain=0.18)
    write(f"{group}_place", d)

# UI click: tight 1.2kHz blip
n = int(0.04 * SR)
t = np.arange(n) / SR
write("ui_click", np.sin(2 * np.pi * 1200 * t) * env(n, 0.001, 0.012) * 0.5)

print("done")
