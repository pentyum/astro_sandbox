"""Render Mandarin replay narration to 44.1 kHz mono PCM16 WAVs with local MeloTTS."""

import argparse
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import wave


ROOT = Path(os.environ.get("ASTRO_TTS_HOME", "/mnt/data/yaoyao/astro-catalog-import/replay-tts"))


def jobs(args, parser):
    if args.manifest:
        if args.files or args.text_file or args.output:
            parser.error("use either --manifest or a single input/output pair")
        base = args.manifest.resolve().parent
        items = json.loads(args.manifest.read_text(encoding="utf-8-sig"))
        if not isinstance(items, list) or not items:
            parser.error("manifest must be a nonempty JSON array")
        entries = []
        for item in items:
            if not isinstance(item, dict) or ("text" in item) == ("text_file" in item):
                parser.error("each manifest entry needs text or text_file, and output")
            if not isinstance(item.get("output"), str) or not item["output"]:
                parser.error("each manifest entry needs an output path")
            text = item["text"] if "text" in item else (base / item["text_file"]).read_text(encoding="utf-8-sig")
            entries.append((text, base / item["output"]))
    else:
        if args.files and (args.text_file or args.output or len(args.files) != 2):
            parser.error("expected TEXT_FILE OUTPUT_WAV or --text-file FILE --output WAV")
        if args.files:
            source, output = map(Path, args.files)
        elif args.text_file and args.output:
            source, output = args.text_file, args.output
        else:
            parser.error("missing text file and output WAV")
        entries = [(source.read_text(encoding="utf-8-sig"), output)]
    if any(not isinstance(text, str) or not re.search(r"[^\W_]", text) for text, _ in entries):
        parser.error("each narration must contain pronounceable text")
    if len({output.resolve() for _, output in entries}) != len(entries):
        parser.error("duplicate output paths in manifest")
    return entries


def passages(text):
    # Give the model sentence context while bounding inference memory for long reports.
    for paragraph in text.splitlines():
        remaining = paragraph.strip()
        while len(remaining) > 180:
            breaks = list(re.finditer(r"[。！？；，,.!?;\s]", remaining[:180]))
            stop = breaks[-1].end() if breaks else 180
            chunk, remaining = remaining[:stop], remaining[stop:].lstrip()
            if re.search(r"[^\W_]", chunk):
                yield chunk
        if re.search(r"[^\W_]", remaining):
            yield remaining


def load_voice():
    import sherpa_onnx as sherpa

    model = ROOT / "vits-melo-tts-zh_en"
    voice = sherpa.OfflineTtsVitsModelConfig(
        model=str(model / "model.onnx"), tokens=str(model / "tokens.txt"),
        lexicon=str(model / "lexicon.txt"))
    cfg = sherpa.OfflineTtsConfig(
        model=sherpa.OfflineTtsModelConfig(vits=voice, num_threads=2, provider="cpu"),
        rule_fsts=",".join(str(model / n) for n in ("phone.fst", "date.fst", "number.fst")),
        max_num_sentences=1)
    if not cfg.validate():
        raise ValueError(f"invalid offline TTS model in {model}")
    return sherpa.OfflineTts(cfg)


def render(voice, text, output, speed):
    import numpy as np
    import sherpa_onnx as sherpa

    config = sherpa.GenerationConfig()
    config.sid = 0
    config.speed = speed
    output.parent.mkdir(parents=True, exist_ok=True)
    tmp = tempfile.NamedTemporaryFile(dir=output.parent, prefix=".narrate-", suffix=".wav", delete=False)
    try:
        with tmp, wave.open(tmp, "wb") as wav:
            wav.setparams((1, 2, 44100, 0, "NONE", "not compressed"))
            audible = False
            for number, phrase in enumerate(passages(text)):
                audio = voice.generate(phrase, config)
                signal = np.asarray(audio.samples, dtype=np.float32)
                if audio.sample_rate != 44100 or not signal.size or not np.isfinite(signal).all():
                    raise ValueError("model produced invalid audio")
                peak = float(np.max(np.abs(signal)))
                if peak > 0.002:
                    audible = True
                    rms = float(np.sqrt(np.mean(np.square(signal))))
                    # Keep short segments intelligible at a consistent playback volume.
                    signal = signal * min(0.10 / rms, 0.89 / peak, 6.0)
                samples = np.rint(np.clip(signal, -1, 1) * 32767).astype("<i2")
                if number:
                    wav.writeframes(b"\x00\x00" * 5292)
                wav.writeframes(samples.tobytes())
            if not audible:
                raise ValueError("model produced silent narration")
        os.replace(tmp.name, output)
    finally:
        Path(tmp.name).unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("files", metavar="PATH", nargs="*")
    parser.add_argument("--text-file", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--manifest", type=Path, help='JSON list of {"text":"…","output":"segment.wav"}')
    parser.add_argument("--speed", type=float, default=1.0)
    args = parser.parse_args()
    if not 0.5 <= args.speed <= 2:
        parser.error("--speed must be between 0.5 and 2")
    interpreter = ROOT / "venv" / "bin" / "python"
    if Path(sys.prefix).resolve() != (ROOT / "venv").resolve():
        if not interpreter.is_file():
            parser.error(f"missing local TTS runtime: {interpreter}")
        os.execv(str(interpreter), [str(interpreter), str(Path(__file__).resolve()), *sys.argv[1:]])
    entries = jobs(args, parser)
    voice = load_voice()
    for text, output in entries:
        render(voice, text, output, args.speed)


if __name__ == "__main__":
    main()
