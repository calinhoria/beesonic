"""beesonic YouTube backend using pytubefix (https://github.com/JuanBindez/pytubefix), used as documented.

usage: backend_pytubefix.py stream|url <video id> <info.json>
  stream: audio bytes (as YouTube serves them) on stdout, "progress <0..100>" lines on stderr
  url:    not offered (exit 3): pytubefix downloads the stream itself, beesonic does not proxy its URLs
stream writes the video's metadata to <info.json> (yt-dlp info field names).
The client can be chosen with BEESONIC_PYTUBEFIX_CLIENT (default WEB: pytubefix generates the
PO token itself with BotGuard on its bundled node, see docs/user/po_token.rst).
"""
import json
import os
import sys

from pytubefix import YouTube


def main():
    cmd, vid, info_path = sys.argv[1], sys.argv[2], sys.argv[3]
    if cmd != "stream":
        sys.exit(3)
    client = os.environ.get("BEESONIC_PYTUBEFIX_CLIENT", "WEB")
    last = [-1]

    def on_progress(stream, chunk, bytes_remaining):
        if stream.filesize:
            pct = int((stream.filesize - bytes_remaining) * 100 / stream.filesize)
            if pct != last[0]:
                last[0] = pct
                print(f"progress {pct}", file=sys.stderr, flush=True)

    yt = YouTube("https://www.youtube.com/watch?v=" + vid, client, on_progress_callback=on_progress)
    s = yt.streams.get_audio_only()
    if s is None:
        sys.exit("no audio stream")
    category = ""
    try:
        category = yt.vid_info.get("microformat", {}).get("playerMicroformatRenderer", {}).get("category", "") or ""
    except Exception:
        pass
    info = {
        "title": yt.title or "",
        "uploader": yt.author or "",
        "upload_date": yt.publish_date.strftime("%Y%m%d") if yt.publish_date else "",
        "description": yt.description or "",
        "categories": [category] if category else [],
        "thumbnail": yt.thumbnail_url or "",
        "duration": yt.length or 0,
    }
    with open(info_path, "w") as f:
        json.dump(info, f)
    s.stream_to_buffer(sys.stdout.buffer)
    sys.stdout.buffer.flush()


if __name__ == "__main__":
    main()
