#!/usr/bin/env python3
"""Same artist/title normalisation ytdl.sh applies, for one file: ytnorm.py FILE [CANONICAL_ARTIST]"""
import re, sys, unicodedata
from mutagen.mp3 import MP3
from mutagen.easyid3 import EasyID3

def cleanTitle(title, artist=None):
    if not title:
        return title
    t = title
    junk = r"official|videoclip|online video|music video|lyrics?|audio|hd|4k|remaster|remix|subtitles|original|mv|clip|video|version"
    t = re.sub(r",\s*[\(\[]\s*(?:" + junk + r").*?[\)\]]", "", t, flags=re.I)
    t = re.sub(r"[\(\[]\s*(?:" + junk + r").*?[\)\]]", "", t, flags=re.I)
    t = re.sub(r"\[\s*(?:4k|hd|remaster|remix|video|version)\s*\]", "", t, flags=re.I)
    t = re.sub(r"^[\s,|–—]+", "", t)
    m = re.match(r"^.+?\s+(?:-|–|—)\s+(.*)$", t)
    if m and m.group(1).strip():
        t = m.group(1)
    t = re.sub(r"[|\-–—]\s*(?:" + junk + r").*$", "", t, flags=re.I)
    t = re.sub(r"\s+(?:original\s+)?version\s+\w+", "", t, flags=re.I)
    t = "".join(c for c in t if unicodedata.category(c) != "So")
    t = re.sub(r"\s+", " ", t).strip()
    t = re.sub(r"^[\s\-|,–—]+", "", t)
    t = re.sub(r"[\s\-|,–—]+$", "", t)
    if not t and artist:
        t2 = re.sub(re.escape(artist), "", title, flags=re.I)
        t2 = re.sub(r"^[\s\-–—|,'\"]+|[\s\-–—|,'\"]+$", "", t2).strip()
        t2 = re.sub(r"\s+", " ", t2).strip()
        if t2:
            t = t2
    return t if t else title

f = sys.argv[1]
dbp = sys.argv[2] if len(sys.argv) > 2 else ""
audio = MP3(f, ID3=EasyID3)
art = audio.get("artist", [None])[0]
tit = audio.get("title", [None])[0]
changed = False
if art:
    canon = ""
    if dbp:
        try:
            import sqlite3
            c = sqlite3.connect("file:" + dbp + "?mode=ro", uri=True, timeout=5)
            r = c.execute("SELECT name FROM artists WHERE name=? COLLATE NOCASE", (art,)).fetchone()
            canon = r[0] if r else ""
            c.close()
        except Exception:
            pass
    norm = canon or (art.strip().title() if art.islower() or art.isupper() else art.strip())
    if norm != art:
        audio["artist"] = norm
        if "albumartist" in audio and audio["albumartist"][0].casefold() == art.casefold():
            audio["albumartist"] = norm
        changed = True
        art = norm
if tit:
    c = cleanTitle(tit, art)
    if c and c != tit:
        audio["title"] = c
        changed = True
if changed:
    audio.save()
