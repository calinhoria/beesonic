"""Turn downloaded YouTube audio into the library file yt-dlp used to make:
"<sanitized title>_<id>.mp3", MP3 (VBR -q:a 5), tags title/artist/date/genre/description/synopsis/purl/comment and the
thumbnail embedded as a PNG front cover.

usage: ytsave.py <audio file> <info.json> <music dir> <video id> <work dir>   -> prints the final path
"""
import errno
import itertools
import json
import os
import re
import shutil
import subprocess
import sys
import unicodedata
import urllib.request

# ---- copied from yt-dlp (yt_dlp/utils/_utils.py), so names match the files ytdl.sh / yt-dlp made ----
ACCENT_CHARS = dict(zip('ÂÃÄÀÁÅÆÇÈÉÊËÌÍÎÏÐÑÒÓÔÕÖŐØŒÙÚÛÜŰÝÞßàáâãäåæçèéêëìíîïðñòóôõöőøœùúûüűýþÿ',
                        itertools.chain('AAAAAA', ['AE'], 'CEEEEIIIIDNOOOOOOO', ['OE'], 'UUUUUY', ['TH', 'ss'],
                                        'aaaaaa', ['ae'], 'ceeeeiiiionooooooo', ['oe'], 'uuuuuy', ['th'], 'y'), strict=True))
NO_DEFAULT = object()


def sanitize_filename(s, restricted=False, is_id=NO_DEFAULT):
    if s == '':
        return ''

    def replace_insane(char):
        if restricted and char in ACCENT_CHARS:
            return ACCENT_CHARS[char]
        elif not restricted and char == '\n':
            return '\0 '
        elif is_id is NO_DEFAULT and not restricted and char in '"*:<>?|/\\':
            return {'/': '⧸', '\\': '⧹'}.get(char, chr(ord(char) + 0xfee0))
        elif char == '?' or ord(char) < 32 or ord(char) == 127:
            return ''
        elif char == '"':
            return '' if restricted else '\''
        elif char == ':':
            return '\0_\0-' if restricted else '\0 \0-'
        elif char in '\\/|*<>':
            return '\0_'
        if restricted and (char in '!&\'()[]{}$;`^,#' or char.isspace() or ord(char) > 127):
            return '' if unicodedata.category(char)[0] in 'CM' else '\0_'
        return char

    if restricted and (is_id is NO_DEFAULT or not is_id):
        s = unicodedata.normalize('NFKC', s)
    s = re.sub(r'[0-9]+(?::[0-9]+)+', lambda m: m.group(0).replace(':', '_'), s)
    result = ''.join(map(replace_insane, s))
    if is_id is NO_DEFAULT:
        result = re.sub(r'(\0.)(?:(?=\1)..)+', r'\1', result)
        STRIP_RE = r'(?:\0.|[ _-])*'
        result = re.sub(f'^\0.{STRIP_RE}|{STRIP_RE}\0.$', '', result)
    result = result.replace('\0', '') or '_'

    if not is_id:
        while '__' in result:
            result = result.replace('__', '_')
        result = result.strip('_')
        if restricted and result.startswith('-_'):
            result = result[2:]
        if result.startswith('-'):
            result = '_' + result[len('-'):]
        result = result.lstrip('.')
        if not result:
            result = '_'
    return result
# ---- end of copy ----


def file_name(title, vid):
    """yt-dlp's "%(title)#S_%(id)s.mp3"."""
    return sanitize_filename(title or vid, restricted=True) + '_' + vid + '.mp3'


def cover(info, work):
    """The thumbnail as PNG (what yt-dlp --embed-thumbnail puts in an MP3), or None."""
    url = info.get('thumbnail') or ''
    if not url:
        return None
    raw, png = os.path.join(work, 'thumb'), os.path.join(work, 'cover.png')
    try:
        req = urllib.request.Request(url, headers={'User-Agent': 'Mozilla/5.0'})
        with urllib.request.urlopen(req, timeout=20) as r, open(raw, 'wb') as f:
            shutil.copyfileobj(r, f)
        subprocess.run(['ffmpeg', '-nostdin', '-v', 'error', '-y', '-i', raw, png], check=True)
        return png
    except Exception as e:
        print(f'cover: {e}', file=sys.stderr)
        return None


def move(out, final):
    """Into the library, where a half-written song is never seen: from another disk it is copied under a hidden name."""
    part = os.path.join(os.path.dirname(final), '.' + os.path.basename(final) + '.part')
    try:
        os.replace(out, final)
        return
    except OSError as e:
        if e.errno != errno.EXDEV:
            raise
    try:
        shutil.copyfile(out, part)
        os.replace(part, final)
    except BaseException:
        if os.path.exists(part):
            os.remove(part)
        raise


def main():
    audio, info_path, music, vid, work = sys.argv[1:6]
    with open(info_path) as f:
        info = json.load(f)
    url = 'https://www.youtube.com/watch?v=' + vid
    tags = {
        'title': info.get('title') or '',
        'artist': info.get('uploader') or '',
        'date': info.get('upload_date') or '',
        'genre': (info.get('categories') or [''])[0] or '',
        'description': info.get('description') or '',
        'synopsis': info.get('description') or '',
        'purl': url,
        'comment': url,
    }
    png = cover(info, work)
    out = os.path.join(work, 'out.mp3')
    cmd = ['ffmpeg', '-nostdin', '-v', 'error', '-y', '-i', audio]
    if png:
        cmd += ['-i', png, '-map', '0:a:0', '-map', '1:0', '-c:v', 'png', '-disposition:v:0', 'attached_pic',
                '-metadata:s:v', 'title=Album cover', '-metadata:s:v', 'comment=Cover (front)']
    else:
        cmd += ['-map', '0:a:0']
    # only our tags: the source's own (e.g. the HLS stream's transport timestamp) are dropped
    cmd += ['-map_metadata', '-1', '-c:a', 'libmp3lame', '-q:a', '5', '-id3v2_version', '3']
    for k, v in tags.items():
        if v:
            cmd += ['-metadata', f'{k}={v}']
    cmd.append(out)
    subprocess.run(cmd, check=True)
    final = os.path.join(music, file_name(info.get('title'), vid))
    move(out, final)
    print(final)


if __name__ == '__main__':
    main()
