"""Private, process-safe cache of validated page narration WAVs."""
import argparse
import hashlib
import io
import json
import sqlite3
import wave
from contextlib import closing
from pathlib import Path


class AudioCache:
    def __init__(self, directory):
        directory = Path(directory)
        directory.mkdir(mode=0o700, parents=True, exist_ok=True)
        self.file = directory / "audio.sqlite3"
        with closing(self.connect()) as db, db:
            db.execute("PRAGMA auto_vacuum=FULL")
            db.execute("CREATE TABLE IF NOT EXISTS metadata (id INTEGER PRIMARY KEY, generation INTEGER NOT NULL)")
            db.execute("INSERT OR IGNORE INTO metadata VALUES (1,0)")
            db.execute("CREATE TABLE IF NOT EXISTS clips (key TEXT PRIMARY KEY, wav BLOB NOT NULL) WITHOUT ROWID")
            self.generation = db.execute("SELECT generation FROM metadata WHERE id=1").fetchone()[0]

    def connect(self):
        return sqlite3.connect(self.file, timeout=60)

    @staticmethod
    def key(user, voice_identity, text, factor):
        encoded = json.dumps(["pcm16-44100-zh-v1", str(user), voice_identity, text, factor],
                             ensure_ascii=False, separators=(",", ":")).encode()
        return hashlib.sha256(encoded).hexdigest()

    def restore(self, key, track, factor):
        with closing(self.connect()) as db, db:
            row = db.execute("SELECT wav FROM clips WHERE key=?", (key,)).fetchone()
            if row is None:
                return False
            track.path.write_bytes(row[0])
            if track.ready(factor):
                return True
            track.path.unlink()
            db.execute("DELETE FROM clips WHERE key=?", (key,))
            return False

    def save(self, key, track, factor):
        if not track.ready(factor):
            return
        data = track.path.read_bytes()
        with wave.open(io.BytesIO(data), "rb") as audio:
            if not any(audio.readframes(audio.getnframes())):
                return
        with closing(self.connect()) as db, db:
            # Jobs opened before an administrator cleared the cache must not refill it.
            db.execute("INSERT OR IGNORE INTO clips SELECT ?,? FROM metadata WHERE id=1 AND generation=?",
                       (key, data, self.generation))

    def stats(self, clear=False):
        with closing(self.connect()) as db:
            with db:
                if clear:
                    db.execute("UPDATE metadata SET generation=generation+1 WHERE id=1")
                    db.execute("DELETE FROM clips")
            count, size = db.execute("SELECT count(*),coalesce(sum(length(wav)),0) FROM clips").fetchone()
        return {"entries": count, "audioBytes": size, "diskBytes": self.file.stat().st_size}


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("operation", choices=["stats", "clear"])
    cli.add_argument("directory", type=Path)
    args = cli.parse_args()
    print(json.dumps(AudioCache(args.directory).stats(clear=args.operation == "clear")))
