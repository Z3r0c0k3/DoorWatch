"""Split the supplied KR-v1 recording into interaction sounds, preview and WAVs.

Run from the repository root with Python, numpy, soundfile and imageio-ffmpeg.
Cuts are in seconds on the libsndfile timeline. A different take needs its own
cut list, even when the words are identical.
"""
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import subprocess
from zipfile import ZIP_DEFLATED, ZipFile

import imageio_ffmpeg
import numpy as np
import soundfile as sf

SOURCE = Path("ellenjoe-voice/Ellen-Joe-KR-v1.mp3")
EXPECTED = "933126d91eeb19d529c67bd8f0a17f751a83e29f25dd18f8db4eddcb22a577ff"
ASSETS = Path("apps/android/app/src/main/assets/voices/ellen")
DOCS = Path("docs/audio")
# Preserve the pause in curious_1. The short intake before “잠깐” starts line 8.
CUTS = [
    ("hello_1", 0.072, 1.220),
    ("hello_2", 1.948, 3.827),
    ("hello_3", 4.752, 6.760),
    ("curious_1", 7.774, 9.590),
    ("curious_2", 10.403, 11.860),
    ("curious_3", 12.599, 13.880),
    ("surprise_1", 14.644, 16.035),
    ("surprise_2", 16.035, 18.275),
    ("surprise_3", 19.061, 21.095),
    ("cheer_1", 22.090, 23.720),
    ("cheer_2", 24.379, 26.180),
    ("cheer_3", 26.848, 28.360),
]


def loudness(audio, rate):
    cmd = [
        imageio_ffmpeg.get_ffmpeg_exe(), "-nostdin", "-hide_banner", "-nostats",
        "-f", "f32le", "-ar", str(rate), "-ac", "1", "-i", "pipe:0",
        "-af", "loudnorm=I=-21:TP=-2:LRA=7:print_format=json", "-f", "null", "-",
    ]
    run = subprocess.run(cmd, input=audio.astype("<f4").tobytes(), capture_output=True, check=True)
    log = run.stderr.decode("utf-8", errors="replace")
    result = json.loads(log[log.rindex("{"):log.rindex("}") + 1])
    return float(result["input_i"]), float(result["input_tp"])


def render(samples, rate, start, end):
    audio = samples[round(start * rate):round(end * rate)].copy()
    # Fades are confined to quiet edges. One constant gain preserves the delivery.
    for part, seconds in [(audio, .006), (audio[::-1], .010)]:
        n = round(seconds * rate)
        part[:n] *= .5 - .5 * np.cos(np.linspace(0, np.pi, n))
    level, peak = loudness(audio, rate)
    audio *= 10 ** (min(-21 - level, -2.25 - peak) / 20)
    ogg = BytesIO()
    sf.write(ogg, audio, rate, format="OGG", subtype="VORBIS", compression_level=.21)
    ogg.seek(0)
    decoded, hz = sf.read(ogg)
    level, peak = loudness(decoded, hz)
    if (len(audio) != len(decoded) or rate != hz or not .3 < len(audio) / rate < 3.2
            or not -22 < level < -20 or peak > -1):
        raise ValueError(f"Unexpected voice clip at {start}s: {level} LUFS, {peak} dBTP")
    wav = BytesIO()
    sf.write(wav, audio, rate, format="WAV", subtype="PCM_16")
    print(f"{start:6.3f}–{end:6.3f} s   {level:.1f} LUFS   {peak:.1f} dBTP")
    return ogg.getvalue(), wav.getvalue(), decoded


def main():
    if sha256(SOURCE.read_bytes()).hexdigest() != EXPECTED:
        raise ValueError("Check the recording version before using the KR-v1 timecodes")
    signal, rate = sf.read(SOURCE)
    if rate != 44100 or signal.ndim != 1:
        raise ValueError("Expected 44.1 kHz mono")
    clips = {key: render(signal, rate, start, end) for key, start, end in CUTS}
    ASSETS.mkdir(parents=True, exist_ok=True)
    DOCS.mkdir(parents=True, exist_ok=True)
    preview = []
    with ZipFile(DOCS / "ellen-kr-v1-clips.zip", "w", compression=ZIP_DEFLATED) as archive:
        for i, (key, (ogg, wav, decoded)) in enumerate(clips.items(), 1):
            (ASSETS / f"{key}.ogg").write_bytes(ogg)
            archive.writestr(f"{i:02d}_{key}.wav", wav)
            if preview:
                preview.append(np.zeros(round(rate * .36)))
            preview.append(decoded)
    sf.write(DOCS / "figure-ko-preview.wav", np.concatenate(preview), rate, subtype="PCM_16")


if __name__ == "__main__":
    main()
