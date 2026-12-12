"""Render an observer replay JSON as a narrated, hardware-encoded H.264/AAC movie."""

import argparse
import json
import math
import os
import subprocess
import sys
import tempfile
import threading
from contextlib import contextmanager
from dataclasses import asdict, replace
from pathlib import Path
from replay_canvas import Camera, browser_executable, web_canvas
from replay_encoder import select_hardware_encoder
from replay_manifest import read_manifest
from replay_media import run as media_run
from replay_overlay import GLOBE_ORIGIN, GLOBE_SIZE, MAP, overlay, portrait_layer, sky_image
from replay_speech import HZ, audio_segments, spoken_text
from replay_storyboard import field, storyboard
from replay_style import PANEL as SURFACE
from replay_timeline import LEAD_SAMPLES, append_audio, audio_timeline
from xml.etree import ElementTree


class RenderProgress:
    def __init__(self, total):
        value = os.environ.get("ASTRO_VIDEO_PROGRESS_FILE")
        self.path = Path(value) if value else None
        self.total = total

    def report(self, stage, completed):
        if self.path is None:
            return
        temporary = self.path.with_suffix(".tmp")
        temporary.write_text(json.dumps({"stage": stage, "completed": completed, "total": self.total}), encoding="utf-8")
        os.replace(temporary, self.path)

    @contextmanager
    def audio(self, pages, duration_factor, on_ready=None):
        if self.path is None:
            yield
            return
        self.report("audio", 0)
        stopped = threading.Event()

        def monitor():
            pending = set(range(len(pages)))
            while pending and not stopped.wait(1):
                finished = {i for i in pending if pages[i].ready(duration_factor)}
                if finished:
                    if on_ready:
                        for index in finished:
                            on_ready(index)
                    pending.difference_update(finished)
                    self.report("audio", self.total - len(pending))

        thread = threading.Thread(target=monitor, daemon=True)
        thread.start()
        try:
            yield
        finally:
            stopped.set()
            thread.join()


def speech_cue_times(pages, voices, work):
    indices = [i for i, page in enumerate(pages) if page.cues]
    if not indices:
        return {}
    manifest, output = work / "speech-cues.json", work / "cue-times.json"
    rows = [{"wav": str(voices[i]), "text": spoken_text(pages[i].speech),
             "offsets": [cue.offset for cue in pages[i].cues]} for i in indices]
    manifest.write_text(json.dumps(rows, ensure_ascii=False), encoding="utf-8")
    media_run("speech-cues", manifest, output)
    results = json.loads(output.read_text())
    return {i: result["seconds"] for i, result in zip(indices, results, strict=True)}


def page_intervals(page, seconds, frames, fps, canvas, initial_camera=None):
    # Keep the observer's field of view. Pan only if the target or reticle
    # would be clipped by the viewport, title, or coordinate strip.
    state = replace(page, camera=initial_camera or canvas.camera(page.sky))
    start = 0
    count = len(page.cues)
    if count >= frames:
        raise ValueError("引用数超过此页可用的视频帧数")
    for i, (cue, t) in enumerate(zip(page.cues, seconds, strict=True)):
        frame = max(start + 1, min(frames - count + i, math.ceil((t + LEAD_SAMPLES / HZ) * fps - 1e-9)))
        yield start, frame, state
        camera = state.camera
        focus = cue.focus
        point = canvas.project(camera, focus)
        if not point or not (30 <= point[0] <= MAP[0] - 30 and 73 <= point[1] <= MAP[1] - 63):
            camera = Camera(focus.az, focus.alt, camera.fov)
        state = replace(page, camera=camera, sky=cue.sky, focus=focus)
        start = frame
    yield start, frames, state


def different_view(source, target):
    return source is not None and (source.sky is not target.sky or source.camera != target.camera
                                   or source.focus != target.focus)


def page_shots(page, previous, seconds, frames, fps, canvas, transition_frames):
    # Each cue is an arrival deadline on the existing audio clock. Allocate the pan
    # before that frame and hold the final view until the next pan starts.
    initial = previous.camera if previous and previous.sky is page.sky else None
    intervals = list(page_intervals(page, seconds, frames, fps, canvas, initial))
    first = intervals[0][2]
    next_cue = intervals[1][0] if len(intervals) > 1 else None
    entering = different_view(previous, first)
    if entering and next_cue is not None and next_cue <= transition_frames:
        # With an early citation, move straight from the last frame to the target.
        # Stopping at the default centre on the way would consume the available frames.
        anchors = [(start, view) for start, _, view in intervals[1:]]
    else:
        room = (next_cue - 1) // 2 if next_cue is not None else frames - 1
        arrival = min(transition_frames, room) if entering else 0
        anchors = [(arrival, first)] + [(start, view) for start, _, view in intervals[1:]]

    starts = [0]
    for (last, last_view), (arrival, _) in zip(anchors, anchors[1:]):
        # Keep each spoken label readable during rapid enumerations while still
        # reaching every subsequent target on its cue.
        hold = max(1, min(round(.20 * fps), (arrival - last) // 3)) if last_view.focus else 1
        starts.append(max(last + hold, arrival - transition_frames))
    for (arrival, view), start, end in zip(anchors, starts, starts[1:] + [frames], strict=True):
        yield end - start, arrival - start, view


def video_clip(canvas, work, page, previous, job, steps, serial, total, frames, fps, transition_frames, encoder,
               part=0, movement=None, start_frame=0, spin_offset=0):
    path = work / f"scene-{serial:05}-{part:03}.mp4"
    shift = min(transition_frames, frames - 1) if different_view(previous, page) else 0
    film = job.get("siteFilm") if page.uses_sky else None
    def position(frame):
        return page.journey.view(movement.progress(start_frame+frame),page.camera)[3]
    # The globe and sky use the same absolute frame clock, including across caption pages and CDP batches.
    globes = canvas.globe_frames(page.board_step,start_frame,frames,fps,bool(movement),
            position if movement and not film.get("journeys") else None,asdict(movement) if movement else None,spin_offset) if film else None
    if not page.uses_sky:
        shift = 0
    cmd = encoder.command(fps, frames, 0 if film or movement else frames - shift - 1) + [str(path)]
    with tempfile.TemporaryFile() as errors:
        proc = subprocess.Popen(cmd, stdin=subprocess.PIPE, stderr=errors)
        try:
            for k in range(frames if film or movement else shift + 1):
                if not page.uses_sky:
                    frame = overlay(page,job,steps,serial,total,None)
                elif movement and (k==0 or start_frame+k<=movement.arrive):
                    current=start_frame+k
                    left,right,mix,site,camera = page.journey.view(movement.progress(current),page.camera)
                    if current < movement.depart and previous:
                        cur = canvas.image(left,camera,previous.sky,(current-movement.first)/(movement.depart-movement.first))
                    else:
                        cur = canvas.station_image(left,right,camera,mix,site)
                    frame = overlay(page,job,steps,serial,total,cur,site)
                elif k <= shift:
                    # The final frame of the preceding clip is already at fraction zero.
                    f = (k + 1) / (shift + 1)
                    smooth = f * f * (3 - 2 * f)
                    camera = (
                        previous.camera.blend(page.camera, smooth) if k < shift else page.camera
                    )
                    cur = sky_image(canvas, page.sky, camera, page.focus, page.kind == "opening", previous, smooth)
                    # Announce the new lock only once the camera has reached it.
                    shown = replace(page, focus=None) if page.focus and k < shift else page
                    frame = overlay(shown, job, steps, serial, total, cur)
                if film:
                    globe=next(globes)
                    x,y=GLOBE_ORIGIN
                    frame.paste(SURFACE,(x,y,x+GLOBE_SIZE,y+GLOBE_SIZE))
                    frame.paste(globe,GLOBE_ORIGIN,globe)
                proc.stdin.write(frame.tobytes())
            proc.stdin.close()
            if proc.wait():
                raise RuntimeError("ffmpeg 视频编码失败")
        except BaseException:
            if proc.poll() is None:
                proc.kill()
            proc.wait()
            errors.seek(0)
            detail = errors.read(2048).decode(errors="replace")
            if detail:
                print(detail, file=sys.stderr)
            raise
    return path


def render(input_file, output_file, fps):
    output_file.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryFile(dir=output_file.parent) as storage:
        with input_file.open(encoding="utf-8-sig") as source:
            job = read_manifest(source, storage)
        render_job(job, output_file, fps)


def render_job(job, output_file, fps):
    settings = job.get("settings") or {}
    fps = settings.get("fps", 30) if fps is None else fps
    if not isinstance(fps, int) or fps <= 0 or HZ % fps:
        raise ValueError("帧速率须为能整除 44100 的正整数")
    transition_seconds = settings.get("transitionSeconds", 0.85)
    if not 0.25 <= transition_seconds <= 2:
        raise ValueError("无效的转场时长")
    if not field(job, "renderVersion"):
        # Standalone renders can also read manifests written before version stamping.
        pom = Path(__file__).resolve().parents[1] / "pom.xml"
        job["renderVersion"] = ElementTree.parse(pom).findtext("{*}version") if pom.is_file() else None
    job["portraitLayer"] = portrait_layer(job.pop("observerPortrait", None))
    for actor in (job.get("participants") or {}).values():
        actor["portraitLayer"] = portrait_layer(actor.pop("observerPortrait",None))
    pages, steps = storyboard(job)
    if not pages:
        raise ValueError("没有可渲染的回放内容")
    with tempfile.TemporaryDirectory(prefix=".replay-", dir=output_file.parent) as temp:
        work = Path(temp).resolve()
        browser = browser_executable()
        encoder = select_hardware_encoder(fps)
        print(f"H.264 硬件编码：{encoder}，{fps} fps", flush=True)
        progress = RenderProgress(len(pages))
        voices = audio_segments(pages, work, settings, progress, job.get("speechCacheIdentities"))
        timeline = audio_timeline(pages,voices,fps,transition_seconds)
        cue_times = speech_cue_times(pages, voices, work)
        progress.report("video", 0)
        clips = []
        with web_canvas(work, MAP, browser) as canvas, (work / "track.pcm").open("wb") as track:
            if job.get("siteFilm"):
                canvas.load_globe({**job["siteFilm"], "daylightMaps":job.get("daylightMaps",{})},GLOBE_SIZE)
            previous = None
            for i, (page, voice, slot) in enumerate(zip(pages, voices, timeline, strict=True)):
                # The movie and concatenated PCM track use the same exact integer frame clock.
                append_audio(voice, track, slot, fps)
                frames, movie_frame = slot.frames, slot.first
                if page.image_row is not None:
                    shots = [(frames, 0, page)]
                elif page.journey:
                    camera = previous.camera if previous else canvas.camera(page.journey.origin)
                    shots = [(frames, 0, replace(page, camera=camera))]
                else:
                    shots = page_shots(page, previous, cue_times.get(i, ()), frames, fps, canvas,
                                       round(transition_seconds * fps))
                for part, (length, transition, state) in enumerate(shots):
                    path = video_clip(canvas, work, state, previous, job, steps, i, len(pages), length, fps,
                                      transition, encoder, part, slot.movement, movie_frame, slot.spin_offset)
                    movie_frame += length
                    clips.extend([f"file '{path.name}'", f"duration {length / fps:.9f}"])
                    if state.image_row is None:
                        previous = state
                progress.report("video", i + 1)
                label = "开场旁白" if page.kind == "opening" else f"第 {page.step} 步"
                print(f"片段 {i + 1}/{len(pages)}：{label}", flush=True)
        playlist = work / "scenes.ffconcat"
        playlist.write_text(
            "ffconcat version 1.0\n" + "\n".join(clips) + "\n", encoding="utf-8"
        )
        progress.report("mux", 0)
        movie = work / "movie.mp4"
        subprocess.run([sys.executable, str(Path(__file__).with_name("replay_media.py")),
                        "mux", str(playlist), str(work / "track.pcm"), str(HZ), str(movie)], check=True)
        os.replace(movie, output_file)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("summary", nargs="?", type=Path)
    cli.add_argument("movie", nargs="?", type=Path)
    cli.add_argument("--input", dest="input_file", type=Path)
    cli.add_argument("--output", dest="output_file", type=Path)
    cli.add_argument(
        "--fps", type=int, choices=(12, 15, 18, 20, 21, 25, 28, 30)
    )
    args = cli.parse_args()
    source = args.input_file or args.summary
    dest = args.output_file or args.movie
    if source is None or dest is None:
        cli.error("请指定输入 JSON 和输出 MP4 路径")
    if source.resolve() == dest.resolve():
        cli.error("输入和输出路径必须不同")
    render(source, dest, args.fps)


if __name__ == "__main__":
    main()
