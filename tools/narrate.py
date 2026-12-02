"""Render Mandarin replay narration through the shared MeloTTS backend."""
import os
import sys

from replay_media import run


if __name__ == "__main__":
    home = os.environ.get("ASTRO_TTS_HOME", "/mnt/data/yaoyao/astro-catalog-import/replay-tts")
    run("narrate", home, *sys.argv[1:])
