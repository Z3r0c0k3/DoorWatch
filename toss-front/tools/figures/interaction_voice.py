"""Render Korean interaction clips locally with stock Supertonic 3 styles.

Run with Python 3.11, supertonic==1.3.1, numpy==2.4.6, scipy==1.17.1,
soundfile==0.14.0 and Supertone/supertonic-3 revision
3cadd1ee6394adea1bd021217a0e650ede09a323. No voice samples are needed.
The Android build uses the committed Ogg files and never runs inference.
"""

import argparse
from pathlib import Path

import numpy as np
import soundfile as sf
from scipy import signal
from supertonic import TTS
from supertonic.core import Style

# Punctuation and rate control phrasing independently of the short UI captions.
LINES = [
    ("hello_1", "아... 왔어?", 0.900, 1187, 1),
    ("hello_2", "안녕, 기다렸어.", 0.905, 1193, 1),
    ("hello_3", "또 보네... 반가워.", 0.930, 1210, 1),
    ("curious_1", "응? 나 불렀어?", 1.030, 941, 0),
    ("curious_2", "뭐, 재밌는 거 있어?", 0.955, 836, 1),
    ("curious_3", "할 말이라도, 있어?", 0.930, 839, 1),
    ("surprise_1", "앗, 깜짝이야!", 1.100, 119, 0),
    ("surprise_2", "잠깐! 간지러워.", 1.025, 1337, 1),
    ("surprise_3", "어라... 언제 왔어?", 1.000, 1525, 1),
    ("cheer_1", "조금만 더, 힘내!", 0.900, 1324, 1),
    ("cheer_2", "끝나면 간식 먹자.", 1.035, 942, 0),
    ("cheer_3", "응원은... 해 줄게.", 0.910, 1046, 1),
]
STYLES = [{3: .32, 4: .68}, {3: .34, 4: .53, 1: .13}]


def blend(engine, weights):
    voices = [(engine.get_voice_style(f"F{i}"), w) for i, w in weights.items()]
    return Style(sum(v.ttl * w for v, w in voices), sum(v.dp * w for v, w in voices))


def master(samples, rate):
    # Trim only the outside silence. Preserve the speaker's internal pauses.
    filt = signal.butter(2, 68, btype="highpass", fs=rate, output="sos")
    samples = signal.sosfilt(filt, samples)
    window = int(rate * .007)
    power = signal.fftconvolve(samples ** 2, np.ones(window) / window, mode="same")
    rms = np.sqrt(np.maximum(0, power))
    active = np.flatnonzero(rms >= max(.0006, .009 * rms.max()))
    if not len(active):
        raise ValueError("No speech detected")
    start = max(0, active[0] - int(.045 * rate))
    samples = samples[start:active[-1] + int(.125 * rate)]
    if not .3 < len(samples) / rate <= 3.2:
        raise ValueError("Speech does not fit the reaction duration")
    samples[:300] *= np.linspace(0, 1, 300)
    samples[-1000:] *= np.linspace(1, 0, 1000)
    normalized = np.tanh(samples * (.113 / np.sqrt(np.mean(samples ** 2)))) * .905
    return np.floor(normalized * 32768) / 32768 * .90


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model_dir", type=Path)
    parser.add_argument("output", type=Path, help="Staging directory for the clips and preview")
    args = parser.parse_args()
    engine = TTS(model_dir=args.model_dir, auto_download=False,
                 intra_op_num_threads=4, inter_op_num_threads=1)
    rate = engine.sample_rate
    styles = [blend(engine, weights) for weights in STYLES]
    folder = args.output / "ellen"
    folder.mkdir(parents=True, exist_ok=True)
    preview = []
    for key, text, speed, seed, style in LINES:
        np.random.seed(seed)
        wave, duration = engine.synthesize(
            text=text, voice_style=styles[style], lang="ko",
            total_steps=10, speed=speed, silence_duration=.18,
        )
        clip = master(wave.reshape(-1)[:int(rate * duration[0])], rate)
        target = folder / f"{key}.ogg"
        sf.write(target, clip, rate, format="OGG", subtype="VORBIS", compression_level=.23)
        decoded, hz = sf.read(target)
        preview.extend([signal.resample_poly(decoded, 16000, hz), np.zeros(4800)])
        print(key, f"{len(decoded) / hz:.2f}s")
    sf.write(args.output / "figure-ko-preview.wav", np.concatenate(preview), 16000)


if __name__ == "__main__":
    main()
