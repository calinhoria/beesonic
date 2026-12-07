#!/usr/bin/env python3
"""YouTube Music helper for beesonic: prints JSON. Usage: ytm.py search Q songs|playlists | playlist ID | explore [CC] | channel URL"""
import json, sys
from ytmusicapi import YTMusic

def thumb(t, big=True):
    t = t or []
    return t[-1]["url"] if t else ""

def dur(s):
    try:
        p = [int(x) for x in str(s).split(":")]
    except Exception:
        return 0
    n = 0
    for x in p:
        n = n * 60 + x
    return n

def artists(a):
    return ", ".join(x["name"] for x in (a or []) if x.get("name"))

def track(t):
    return {"id": t.get("videoId") or "", "title": t.get("title") or "", "artist": artists(t.get("artists")),
            "album": (t.get("album") or {}).get("name", "") if isinstance(t.get("album"), dict) else "",
            "duration": t.get("duration_seconds") or dur(t.get("duration")), "cover": thumb(t.get("thumbnails"))}

def main():
    y = YTMusic()
    cmd = sys.argv[1]
    if cmd == "search":
        q, kind = sys.argv[2], sys.argv[3]
        r = y.search(q, filter=kind, limit=25)
        if kind == "songs":
            out = [track(x) for x in r if x.get("videoId")]
        else:
            out = [{"id": x["browseId"], "title": x.get("title", ""), "subtitle": x.get("author", ""),
                    "count": str(x.get("itemCount") or ""), "cover": thumb(x.get("thumbnails"))} for x in r if x.get("browseId")]
    elif cmd == "playlist":
        pid = sys.argv[2]
        if pid.startswith("VL"):
            pid = pid[2:]
        if pid.startswith("MPRE"):  # an album or single from "New releases"
            a = y.get_album(pid)
            cover, by = thumb(a.get("thumbnails")), artists(a.get("artists"))
            tracks = [track(t) for t in a.get("tracks", []) if t.get("videoId")]
            for t in tracks:
                t["cover"], t["artist"] = t["cover"] or cover, t["artist"] or by
            json.dump({"id": pid, "title": a.get("title", ""), "author": by, "cover": cover, "tracks": tracks}, sys.stdout, ensure_ascii=False)
            return
        p = y.get_playlist(pid, limit=200)
        out = {"id": pid, "title": p.get("title", ""), "author": (p.get("author") or {}).get("name", "") if isinstance(p.get("author"), dict) else "",
               "cover": thumb(p.get("thumbnails")), "tracks": [track(t) for t in p.get("tracks", []) if t.get("videoId")]}
    elif cmd == "explore":
        cc = sys.argv[2] if len(sys.argv) > 2 else "ZZ"
        cards = []
        try:
            for i, v in enumerate(y.get_charts(cc).get("videos") or []):
                if v.get("playlistId"):
                    cards.append({"section": "charts", "id": v["playlistId"], "title": v.get("title", ""), "subtitle": "Charts", "cover": thumb(v.get("thumbnails"))})
        except Exception as e:
            print("charts:", e, file=sys.stderr)
        try:
            for a in y.get_explore().get("new_releases") or []:
                if a.get("browseId"):
                    single = a.get("type") == "Single"  # one song: Home lists these in columns, not as cards
                    cards.append({"section": "singles" if single else "releases", "id": a["browseId"], "title": a.get("title", ""),
                                  "subtitle": artists(a.get("artists")) if single else " • ".join(x for x in (a.get("type"), artists(a.get("artists"))) if x),
                                  "cover": thumb(a.get("thumbnails"))})
        except Exception as e:
            print("releases:", e, file=sys.stderr)
        try:  # the playlists of the YouTube Music home page, as tv-dlna's Explore takes them
            seen = {c["id"] for c in cards}
            for shelf in y.get_home(limit=10):
                for pl in shelf.get("contents") or []:
                    if pl and pl.get("playlistId") and not pl.get("videoId") and pl["playlistId"] not in seen:
                        seen.add(pl["playlistId"])
                        cards.append({"section": "featured", "id": pl["playlistId"], "title": pl.get("title", ""),
                                      "subtitle": shelf.get("title", ""), "cover": thumb(pl.get("thumbnails"))})
        except Exception as e:
            print("home:", e, file=sys.stderr)
        want = ["Chill", "Party", "Feel good", "Energize", "Workout", "Focus", "Romance", "Sleep", "Commute"]
        try:
            moods = {m["title"]: m["params"] for grp in y.get_mood_categories().values() for m in grp}
            for name in want:
                if name not in moods:
                    continue
                for pl in (y.get_mood_playlists(moods[name]) or [])[:3]:
                    cards.append({"section": "moods", "id": pl["playlistId"], "title": pl.get("title", ""),
                                  "subtitle": name, "cover": thumb(pl.get("thumbnails"))})
        except Exception as e:
            print("moods:", e, file=sys.stderr)
        out = cards
    elif cmd == "channel":  # the public playlists of a channel
        import yt_dlp
        with yt_dlp.YoutubeDL({"extract_flat": True, "quiet": True, "no_warnings": True, "playlistend": 100}) as d:
            info = d.extract_info(sys.argv[2], download=False)
        name = info.get("channel") or info.get("uploader") or ""
        out = [{"section": "user", "id": e["id"], "title": e.get("title") or e["id"], "subtitle": name,
                "cover": thumb(e.get("thumbnails"))} for e in info.get("entries") or [] if e and e.get("ie_key") == "YoutubeTab"]
    else:
        sys.exit(2)
    json.dump(out, sys.stdout, ensure_ascii=False)

main()
