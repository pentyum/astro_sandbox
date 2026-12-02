"""Invoke the same JVM media engine from the sky renderer and the standalone CLI."""
import json
import os
import subprocess
import sys
from pathlib import Path

MAIN = "moe.pentyum.evernight.agent.media.MediaTool"


def run(*args):
    command = os.environ.get("ASTRO_MEDIA_COMMAND")
    if command:
        launcher = json.loads(command)
    elif jar := os.environ.get("ASTRO_MEDIA_JAR"):
        launcher = ["java", "-cp", jar, MAIN]
    else:
        target = Path(__file__).resolve().parents[1] / "target"
        jars = sorted(target.glob("observatory-*.jar"), key=lambda p: p.stat().st_mtime)
        if not jars:
            raise RuntimeError("请先运行 mvn package，或通过 ASTRO_MEDIA_JAR 指定 evernight-video.jar")
        launcher = ["java", "-Dloader.main=" + MAIN, "-cp", str(jars[-1]),
                    "org.springframework.boot.loader.launch.PropertiesLauncher"]
    subprocess.run([*launcher, *map(str, args)], check=True)


if __name__ == "__main__":
    run(*sys.argv[1:])
