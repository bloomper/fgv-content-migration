#!/usr/bin/env python3
"""Staging only: a mirror of the file archive in which every video is a fake, so that all of it can be migrated
without the disk it would need.

    python3 -I bin/make-staging-mirror.py /tank/import/fgv/archive /tank/staging-mirror [--jobs 4] [--max-seconds N]
                                          [--hardlink] [--dry-run]

Every path of the archive is in the mirror under the same name and with the same modification time. A file that is not
a video (by extensions.tsv) is copied (or hard-linked with --hardlink, on the same file system). A video is replaced by
a fake that ffprobe reads the same way: container (by the extension), codec, size, frame rate, interlacing, duration
and whether it has sound. It shows black, with the file's name burned in where ffmpeg has drawtext, and is silent.
--max-seconds cuts the fakes short instead of keeping the duration.

Then run the migration against the mirror (ARCHIVE_ROOT / ARCHIVE_HOST_PATH = the mirror, and its own WORK_ROOT, as the
hashes are the fakes'): inventory, propose all, try, apply. Needs ffmpeg and ffprobe on the PATH. Safe to run again:
a fake that exists with the original's modification time is left as it is.

Videos ffprobe cannot read are not put in the mirror; they are listed in <mirror>/../<mirror name>-failures.tsv.
"""
import argparse
import concurrent.futures
import json
import os
import shutil
import subprocess
import sys
import tempfile
from fractions import Fraction

CLIP_SECONDS = 10
HERE = os.path.dirname(os.path.abspath(__file__))

# What a fake is made with, by the original's codec: (ffmpeg encoder, extra arguments)
VIDEO_ENCODERS = {
    "h264": ("libx264", ["-preset", "ultrafast", "-crf", "45", "-g", "250", "-pix_fmt", "yuv420p"]),
    "hevc": ("libx265", ["-preset", "ultrafast", "-crf", "45", "-pix_fmt", "yuv420p",
                         "-x265-params", "keyint=250:log-level=error"]),
    "mpeg2video": ("mpeg2video", ["-q:v", "31", "-g", "12", "-pix_fmt", "yuv420p"]),
    "mpeg4": ("mpeg4", ["-q:v", "31", "-g", "250", "-pix_fmt", "yuv420p"]),
    "vp9": ("libvpx-vp9", ["-crf", "50", "-b:v", "0", "-deadline", "realtime", "-cpu-used", "8", "-pix_fmt", "yuv420p"]),
}
DEFAULT_VIDEO = ("libx264", ["-preset", "ultrafast", "-crf", "45", "-g", "250", "-pix_fmt", "yuv420p"])

AUDIO_ENCODERS = {
    "aac": ("aac", ["-b:a", "8k", "-ar", "16000"]),
    "mp3": ("libmp3lame", ["-b:a", "8k", "-ar", "16000"]),
    "mp2": ("mp2", ["-b:a", "32k", "-ar", "32000"]),
    "ac3": ("ac3", ["-b:a", "32k", "-ar", "48000"]),
    "opus": ("libopus", ["-b:a", "6k"]),
    "vorbis": ("libvorbis", ["-b:a", "16k", "-ar", "16000"]),
}
DEFAULT_AUDIO = ("aac", ["-b:a", "8k", "-ar", "16000"])

# Where the extension says nothing ffmpeg can guess a muxer from
MUXERS = {"mts": "mpegts", "m2ts": "mpegts", "vob": "mpeg", "mpg": "mpeg", "mpeg": "mpeg", "3gp": "3gp", "m4v": "mp4"}


def video_extensions():
    found = set()
    with open(os.path.join(HERE, "..", "src", "main", "resources", "rules", "extensions.tsv"), encoding="utf-8") as f:
        for line in f:
            if line.startswith("#") or not line.strip():
                continue
            parts = line.rstrip("\n").split("\t")
            if len(parts) >= 2 and parts[1] == "video":
                found.add(parts[0].lower())
    return found


def probe(path):
    out = subprocess.run(["ffprobe", "-v", "error", "-print_format", "json", "-show_format", "-show_streams", path],
                         capture_output=True, text=True, timeout=300)
    if out.returncode != 0:
        raise RuntimeError(out.stderr.strip() or "ffprobe failed")
    root = json.loads(out.stdout)
    video = audio = None
    for s in root.get("streams", []):
        attached = s.get("disposition", {}).get("attached_pic", 0) == 1
        if video is None and s.get("codec_type") == "video" and not attached:
            video = s
        elif audio is None and s.get("codec_type") == "audio":
            audio = s
    if video is None or int(video.get("width", 0)) <= 0:
        raise RuntimeError("no video stream")
    duration = float(root.get("format", {}).get("duration") or video.get("duration") or 0)
    if duration <= 0:
        raise RuntimeError("no duration")
    rate = video.get("avg_frame_rate") or video.get("r_frame_rate") or "25/1"
    try:
        fps = Fraction(rate)
        if fps <= 0 or fps > 240:
            fps = Fraction(25)
    except (ValueError, ZeroDivisionError):
        fps = Fraction(25)
    order = video.get("field_order", "progressive")
    return {
        "codec": video.get("codec_name", ""),
        "width": int(video["width"]) // 2 * 2,
        "height": int(video["height"]) // 2 * 2,
        "fps": fps,
        "interlaced": order not in ("", "progressive", "unknown"),
        "audio": audio.get("codec_name") if audio else None,
        "duration": duration,
    }


def run(arguments):
    result = subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-y"] + arguments, capture_output=True, text=True)
    if result.returncode != 0:
        raise RuntimeError(result.stderr.strip().splitlines()[-1] if result.stderr.strip() else "ffmpeg failed")


def drawtext(label, with_text):
    if not with_text:
        return ""
    escaped = label.replace("\\", "\\\\").replace("'", "’").replace(":", "\\:").replace("%", "\\%")
    return f",drawtext=text='{escaped}':fontcolor=white:fontsize=h/18:x=(w-text_w)/2:y=(h-text_h)/2"


def encode(info, label, seconds, target, muxer, video_codec, audio_codec, with_text, comment):
    """Encodes `seconds` of black, silent video to target."""
    v_enc, v_args = VIDEO_ENCODERS.get(video_codec, DEFAULT_VIDEO)
    a_enc, a_args = AUDIO_ENCODERS.get(audio_codec or "", DEFAULT_AUDIO)
    fps = info["fps"]
    graph = f"color=c=black:s={info['width']}x{info['height']}:r={fps.numerator}/{fps.denominator}:d={seconds}"
    graph += drawtext(label, with_text)
    if info["interlaced"]:
        graph += ",setfield=tff"
    arguments = ["-f", "lavfi", "-i", graph]
    if info["audio"]:
        arguments += ["-f", "lavfi", "-i", f"anullsrc=r=48000:cl=mono:d={seconds}"]
    arguments += ["-map", "0:v", "-c:v", v_enc] + v_args
    if info["interlaced"] and v_enc in ("libx264", "mpeg2video"):
        arguments += ["-flags", "+ilme+ildct"]
    if info["audio"]:
        arguments += ["-map", "1:a", "-c:a", a_enc] + a_args
    arguments += ["-t", str(seconds), "-metadata", f"comment={comment}"]
    if muxer:
        arguments += ["-f", muxer]
    run(arguments + [target])


def loop(clip, seconds, target, muxer, comment):
    """Repeats a clip to `seconds` without encoding anything."""
    # The concat demuxer, not -stream_loop: that drops a frame at every join, and the frame rate then reads wrong
    listing = clip + ".txt"
    with open(listing, "w", encoding="utf-8") as f:
        f.write(f"file '{os.path.basename(clip)}'\n" * (int(seconds // CLIP_SECONDS) + 1))
    arguments = ["-f", "concat", "-safe", "0", "-i", listing, "-c", "copy", "-t", f"{seconds:.3f}",
                 "-metadata", f"comment={comment}"]
    if muxer:
        arguments += ["-f", muxer]
    run(arguments + [target])


def make_fake(source, target, relative, max_seconds):
    info = probe(source)
    seconds = info["duration"] if not max_seconds else min(info["duration"], max_seconds)
    extension = os.path.splitext(source)[1][1:].lower()
    muxer = MUXERS.get(extension)
    comment = "fake of " + relative
    label = os.path.basename(relative)
    folder = os.path.dirname(target)
    os.makedirs(folder, exist_ok=True)
    temporary = target + ".fake" + os.path.splitext(target)[1]
    attempts = [
        # same codecs and container as the original, text on the picture
        (muxer, info["codec"], info["audio"], True),
        # the same without the text (no drawtext or font)
        (muxer, info["codec"], info["audio"], False),
        # the original's codecs do not fit its container: H.264 and AAC in MP4, which ffprobe reads by content
        ("mp4", "h264", "aac" if info["audio"] else None, False),
    ]
    error = None
    for attempt_muxer, v_codec, a_codec, text in attempts:
        try:
            if os.path.exists(temporary):
                os.remove(temporary)
            if seconds > 3 * CLIP_SECONDS:
                with tempfile.TemporaryDirectory(prefix="clip-", dir=folder) as scratch:
                    clip = os.path.join(scratch, "clip" + os.path.splitext(target)[1])
                    encode(info, label, CLIP_SECONDS, clip, attempt_muxer, v_codec, a_codec, text, comment)
                    loop(clip, seconds, temporary, attempt_muxer, comment)
            else:
                encode(info, label, round(seconds, 3), temporary, attempt_muxer, v_codec, a_codec, text, comment)
            check = probe(temporary)
            if abs(check["duration"] - seconds) > max(2.0, seconds * 0.02):
                raise RuntimeError(f"duration {check['duration']:.1f}s, wanted {seconds:.1f}s")
            os.replace(temporary, target)
            return os.path.getsize(target)
        except (RuntimeError, subprocess.SubprocessError, OSError, ValueError) as e:
            error = e
    if os.path.exists(temporary):
        os.remove(temporary)
    raise RuntimeError(str(error))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("source")
    parser.add_argument("mirror")
    parser.add_argument("--jobs", type=int, default=max(1, (os.cpu_count() or 2) // 2))
    parser.add_argument("--max-seconds", type=float, default=0, help="cut the fakes to this length (default: keep the duration)")
    parser.add_argument("--hardlink", action="store_true", help="hard-link what is not a video instead of copying it")
    parser.add_argument("--dry-run", action="store_true", help="only count what would be copied and faked")
    args = parser.parse_args()

    source, mirror = os.path.abspath(args.source), os.path.abspath(args.mirror)
    if mirror == source or mirror.startswith(source + os.sep):
        sys.exit("The mirror must not be inside the archive")
    for tool in ("ffmpeg", "ffprobe"):
        if shutil.which(tool) is None:
            sys.exit(f"{tool} is not on the PATH")
    videos_ext = video_extensions()

    copies, fakes = [], []
    for folder, dirs, names in os.walk(source):
        dirs.sort()
        for name in sorted(names):
            path = os.path.join(folder, name)
            relative = os.path.relpath(path, source)
            if os.path.islink(path) or not os.path.isfile(path):
                continue
            (fakes if os.path.splitext(name)[1][1:].lower() in videos_ext else copies).append(relative)

    size = lambda files: sum(os.path.getsize(os.path.join(source, f)) for f in files)
    print(f"{len(copies)} files to copy ({size(copies) / 1e9:.1f} GB), {len(fakes)} videos to fake ({size(fakes) / 1e9:.1f} GB)")
    if args.dry_run:
        return

    def unchanged(relative):
        target = os.path.join(mirror, relative)
        return os.path.isfile(target) and int(os.path.getmtime(target)) == int(os.path.getmtime(os.path.join(source, relative)))

    for relative in copies:
        target = os.path.join(mirror, relative)
        if unchanged(relative):
            continue
        os.makedirs(os.path.dirname(target), exist_ok=True)
        if os.path.exists(target):
            os.remove(target)
        if args.hardlink:
            os.link(os.path.join(source, relative), target)
        else:
            shutil.copy2(os.path.join(source, relative), target)
    print("Copied the rest", flush=True)

    failures, done, total_size = [], 0, 0

    def work(relative):
        target = os.path.join(mirror, relative)
        original = os.path.join(source, relative)
        if unchanged(relative):
            return relative, os.path.getsize(target), None
        try:
            made = make_fake(original, target, relative, args.max_seconds)
            stat = os.stat(original)
            os.utime(target, (stat.st_atime, stat.st_mtime))
            return relative, made, None
        except RuntimeError as e:
            return relative, 0, str(e)

    with concurrent.futures.ThreadPoolExecutor(max_workers=args.jobs) as pool:
        for relative, made, error in pool.map(work, fakes):
            done += 1
            if error:
                failures.append((relative, error))
                print(f"[{done}/{len(fakes)}] FAILED {relative}: {error}", flush=True)
            else:
                total_size += made
                print(f"[{done}/{len(fakes)}] {made / 1e6:8.2f} MB  {relative}", flush=True)

    print(f"Fakes: {total_size / 1e6:.0f} MB in {len(fakes) - len(failures)} videos")
    if failures:
        report = mirror.rstrip(os.sep) + "-failures.tsv"
        with open(report, "w", encoding="utf-8") as f:
            for relative, error in failures:
                f.write(f"{relative}\t{error}\n")
        print(f"{len(failures)} videos could not be read; see {report}", file=sys.stderr)


if __name__ == "__main__":
    main()
