"""Synchronous, GUI-independent downloader. Call from a worker thread.

Instagram resolution sends the public post URL to SnapSave and, if necessary,
curl-x. Callers must disclose these third-party services in their UI/docs.
Cancellation is cooperative; an in-flight request is bounded by socket timeouts.
Completed files survive later failures in a batch; unfinished staging is removed.
"""

from __future__ import annotations

import json
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
from collections.abc import Callable
from contextlib import contextmanager
from dataclasses import dataclass
from html.parser import HTMLParser
from pathlib import Path
from typing import Any
from urllib.parse import unquote, urljoin, urlsplit

import requests
import yt_dlp


@dataclass(frozen=True)
class DownloadOptions:
    url: str
    destination: Path
    platform: str = 'AUTO-DETECT'
    quality: str = 'BEST'
    audio_only: bool = False


@dataclass(frozen=True)
class MediaItem:
    url: str
    title: str
    kind: str
    source: str
    index: int = 1


class DownloadError(Exception):
    pass


class DownloadCancelled(DownloadError):
    pass


_MAX_BODY = 8 * 1024 * 1024
_MAX_DECODED = 2 * 1024 * 1024
_TIMEOUT = (10, 20)
_UA = 'Mozilla/5.0'
_JS_STRING = r'''(?:"[^"\\]*(?:\\[\s\S][^"\\]*)*"|'[^'\\]*(?:\\[\s\S][^'\\]*)*')'''
_PACKED = re.compile(
    r'\}\s*\(\s*(' + _JS_STRING + r')\s*,\s*(-?\d+)\s*,\s*('
    + _JS_STRING + r')\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*,\s*(-?\d+)\s*\)\s*\)'
)
_ASSIGNMENT = re.compile(
    r'''document\s*\.\s*getElementById\s*\(\s*(['"])download-section\1\s*\)'''
    r'\s*\.\s*innerHTML\s*=\s*(' + _JS_STRING + r')'
)


def _check(cancel):
    if cancel.is_set():
        raise DownloadCancelled('Download cancelled')


def _url(value):
    if not isinstance(value, str) or not value or re.search(r'[\s\\\x00-\x1f\x7f]', value):
        raise DownloadError('Enter a valid HTTP or HTTPS URL')
    try:
        parsed = urlsplit(value)
        if (parsed.scheme.lower() not in ('http', 'https') or not parsed.hostname
                or parsed.username is not None or parsed.password is not None):
            raise ValueError()
        _ = parsed.port
    except ValueError as exc:
        raise DownloadError('Enter a valid HTTP or HTTPS URL without credentials') from exc
    return value  # Never unquote, normalize, or rebuild a signed media URL.


def _platform(options):
    _url(options.url)
    if options.quality not in ('BEST', '720', '480', '360'):
        raise DownloadError('Unsupported quality')
    if options.platform not in ('AUTO-DETECT', 'TIKTOK', 'INSTAGRAM', 'YOUTUBE', 'TWITTER / X', 'FACEBOOK', 'DIRECT LINK'):
        raise DownloadError('Unsupported platform')
    host = urlsplit(options.url).hostname.lower()
    detected = 'DIRECT LINK'
    for platform, domains in (
        ('INSTAGRAM', ('instagram.com',)),
        ('YOUTUBE', ('youtube.com', 'youtu.be', 'youtube-nocookie.com')),
        ('TIKTOK', ('tiktok.com',)),
        ('TWITTER / X', ('twitter.com', 'x.com')),
        ('FACEBOOK', ('facebook.com', 'fb.watch', 'fb.com')),
    ):
        if any(host == domain or host.endswith('.' + domain) for domain in domains):
            detected = platform
            break
    if options.platform not in ('AUTO-DETECT', 'DIRECT LINK', detected):
        raise DownloadError('URL does not match the selected platform')
    return detected if options.platform == 'AUTO-DETECT' else options.platform


def _instagram_url(url):
    _url(url)
    parsed = urlsplit(url)
    host = parsed.hostname.lower()
    match = re.fullmatch(r'/(p|reel|reels|tv)/([A-Za-z0-9_-]+)/?', parsed.path)
    if not (host == 'instagram.com' or host.endswith('.instagram.com')) or not match:
        raise DownloadError('Use a public Instagram post or reel URL')
    kind = 'reel' if match[1] == 'reels' else match[1]
    return f'https://www.instagram.com/{kind}/{match[2]}/'


class _Session(requests.Session):
    def resolve_redirects(self, *args, **kwargs):
        # Session.send otherwise prepares a requoted _next URL and eagerly reads
        # redirect bodies even with allow_redirects=False. Follow them ourselves.
        yield from ()


@contextmanager
def _response(method, url, cancel, session=None, **kwargs):
    _check(cancel)
    _url(url)
    headers = {'User-Agent': _UA, **kwargs.pop('headers', {})}
    own_session = _Session() if session is None else None
    active_session = own_session or session
    try:
        for _ in range(11):
            _check(cancel)
            request = requests.Request(method, url, headers=headers, **kwargs)
            prepared = active_session.prepare_request(request)
            # Preserve signed path/query bytes, including percent-escape case.
            prepared.url = url
            settings = active_session.merge_environment_settings(url, {}, True, None, None)
            with active_session.send(prepared, timeout=_TIMEOUT, allow_redirects=False, **settings) as response:
                _check(cancel)
                response.raise_for_status()
                _url(response.url)
                if response.status_code in (301, 302, 303, 307, 308):
                    location = response.headers.get('Location')
                    if not location:
                        raise DownloadError('Redirect has no Location URL')
                    url = _url(urljoin(url, location))
                    if response.status_code in (301, 302, 303) and method != 'HEAD':
                        method = 'GET'
                        kwargs = {}
                    continue
                yield response
                return
        raise DownloadError('Too many redirects')
    finally:
        if own_session is not None:
            own_session.close()


def _body(response, cancel):
    chunks = []
    total = 0
    for chunk in response.iter_content(64 * 1024):
        _check(cancel)
        total += len(chunk)
        if total > _MAX_BODY:
            raise DownloadError('Resolver response exceeds the 8 MiB limit')
        chunks.append(chunk)
    _check(cancel)
    try:
        return b''.join(chunks).decode('utf-8-sig')
    except UnicodeDecodeError as exc:
        raise DownloadError('Invalid UTF-8 in resolver response') from exc


def _js_unescape(value):
    def replace(match: re.Match[str]) -> str:
        escape = match[1]
        if escape.startswith(('x', 'u')):
            size = 2 if escape[0] == 'x' else 4
            if len(escape) != size + 1 or not re.fullmatch(r'[0-9a-fA-F]+', escape[1:]):
                raise DownloadError('Invalid JavaScript hex escape')
            return chr(int(escape[1:], 16))
        return {'n': '\n', 'r': '\r', 't': '\t', 'b': '\b', 'f': '\f',
                'v': '\v', '0': '\0', '\n': '', '\r': '', '\r\n': ''}.get(escape, escape)
    if re.search(r'(?<!\\)(?:\\\\)*\\$', value):
        raise DownloadError('Truncated JavaScript escape')
    return re.sub(r'\\(x.{0,2}|u.{0,4}|\r\n|[\s\S])', replace, value)


def _unpack(body, cancel):
    if len(body.encode('utf-8')) > _MAX_BODY:
        raise DownloadError('Resolver response exceeds the 8 MiB limit')
    match = _PACKED.search(body)
    if not match:
        return body
    payload = _js_unescape(match[1][1:-1])
    alphabet = _js_unescape(match[3][1:-1])
    try:
        offset, base = int(match[4]), int(match[5])
    except ValueError as exc:
        raise DownloadError('Invalid SnapSave parameters') from exc
    if not (2 <= base <= 10 and base < len(alphabet) <= 64 and len(set(alphabet)) == len(alphabet)):
        raise DownloadError('Invalid SnapSave base/alphabet')
    if not payload:
        raise DownloadError('Empty SnapSave payload')
    result = bytearray()
    value = digits = 0
    delimiter = alphabet[base]
    for index, character in enumerate(payload):
        if index % 4096 == 0:
            _check(cancel)
        if character == delimiter:
            if not digits or not 0 <= value - offset <= 255:
                raise DownloadError('Invalid SnapSave character segment')
            result.append(value - offset)
            if len(result) > _MAX_DECODED:
                raise DownloadError('Decoded SnapSave payload exceeds size limit')
            value = digits = 0
        else:
            digit = alphabet.find(character)
            digits += 1
            if not 0 <= digit < base or digits > 32:
                raise DownloadError('Invalid SnapSave digit')
            value = value * base + digit
            if value > 2**31 + 254:
                raise DownloadError('SnapSave character segment overflow')
    if digits:
        raise DownloadError('Truncated SnapSave payload')
    try:
        return result.decode('utf-8')
    except UnicodeDecodeError as exc:
        raise DownloadError('Invalid UTF-8 in SnapSave payload') from exc


class _Anchors(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.links = []
        self.anchor = None
        self.hidden = 0

    def handle_starttag(self, tag, attrs):
        if tag in ('script', 'style'):
            self.hidden += 1
        if not self.hidden and tag == 'a':
            self.anchor = (dict(reversed(attrs)), [])

    def handle_data(self, data):
        if self.anchor and not self.hidden:
            self.anchor[1].append(data)

    def handle_endtag(self, tag):
        if tag in ('script', 'style'):
            self.hidden = max(0, self.hidden - 1)
        if tag == 'a' and self.anchor and not self.hidden:
            attrs, text = self.anchor
            self.anchor = None
            def kind(label):
                return {'download photo': 'photo', 'download video': 'video'}.get(
                    ' '.join((label or '').lower().split()))
            title_kind, text_kind = kind(attrs.get('title')), kind(' '.join(text))
            if title_kind and text_kind and title_kind != text_kind:
                return
            media_kind = title_kind or text_kind
            url = attrs.get('href')
            if media_kind and url:
                try:
                    _url(url)
                except DownloadError:
                    return
                self.links.append((url, media_kind))


def _snapsave_parse(body, cancel):
    decoded = _unpack(body, cancel)
    assignments = list(_ASSIGNMENT.finditer(decoded))
    fragments = [_js_unescape(m[2][1:-1]) for m in assignments] if assignments else [decoded]
    parser = _Anchors()
    for fragment in fragments:
        _check(cancel)
        parser.feed(fragment)
    if not parser.links and not assignments and ('\\"' in decoded or "\\'" in decoded):
        parser = _Anchors()
        parser.feed(_js_unescape(decoded))
    seen = set()
    result = []
    for url, kind in parser.links:
        if url not in seen:
            seen.add(url)
            result.append(MediaItem(url, f'Instagram {len(result) + 1}', kind, 'direct', len(result) + 1))
    if not result:
        raise DownloadError('SnapSave returned no valid Download Photo/Video links')
    return result


def _curlx_parse(body, expected):
    try:
        data = json.loads(body)
        if not isinstance(data, dict) or data.get('platform') != 'instagram':
            raise ValueError('wrong platform')
        if _instagram_url(data.get('tweetUrl')) != expected:
            raise ValueError('post mismatch')
        media = data.get('media')
        if not isinstance(media, list):
            raise TypeError('missing media')
        result, seen = [], set()
        for entry in media:
            if not isinstance(entry, dict):
                raise TypeError('invalid media entry')
            kind = {'video': 'video', 'photo': 'photo', 'image': 'photo'}.get(str(entry.get('type')))
            variants = entry.get('variants', [])
            if not kind or not isinstance(variants, list):
                raise ValueError('unsupported media entry')
            candidates = []
            for variant in variants:
                if not isinstance(variant, dict):
                    continue
                content_type = variant.get('contentType', '').split(';')[0].lower()
                if not ((kind == 'video' and content_type == 'video/mp4')
                        or (kind == 'photo' and content_type.startswith('image/'))):
                    continue
                url = _url(variant.get('url'))
                if urlsplit(url).scheme.lower() != 'https':
                    continue
                candidates.append(url)
            if not candidates:
                # Do not silently return an incomplete carousel.
                raise ValueError('media entry has no valid variant')
            url = candidates[0]
            if url not in seen:
                seen.add(url)
                result.append(MediaItem(url, f'Instagram {len(result) + 1}', kind, 'direct', len(result) + 1))
        if not result:
            raise ValueError('no media')
        return result
    except (ValueError, TypeError, AttributeError, DownloadError) as exc:
        raise DownloadError('curl-x returned invalid or mismatched Instagram media') from exc


def _instagram(options, cancel, log):
    clean = _instagram_url(options.url)
    log('Instagram: sending the public post URL to third-party resolver SnapSave (snapsave.app).')
    try:
        with _response('POST', 'https://snapsave.app/action.php', cancel,
                       data={'url': clean}, headers={'Referer': 'https://snapsave.app/',
                                                   'Origin': 'https://snapsave.app'}) as response:
            return _snapsave_parse(_body(response, cancel), cancel)
    except DownloadCancelled:
        raise
    except (requests.RequestException, DownloadError):
        _check(cancel)
        log('SnapSave returned no usable media; sending the public post URL to third-party curl-x.com.')
    try:
        with _response('POST', 'https://www.curl-x.com/api/extract', cancel,
                       json={'url': clean}) as response:
            return _curlx_parse(_body(response, cancel), clean)
    except DownloadCancelled:
        raise
    except (requests.RequestException, DownloadError):
        _check(cancel)
        log('curl-x returned no usable media; trying yt-dlp for Instagram.')
    return _inspect_ytdlp(options, cancel, log)


def _twitter_video_downloader_tokens(html):
    csrf = None
    gql = None
    for tag in re.findall(r'<input\b[^>]*>', html, re.IGNORECASE):
        attrs = {k.lower(): v for k, v in re.findall(r'([a-zA-Z0-9_-]+)\s*=\s*["\']([^"\']*)["\']', tag)}
        if attrs.get('name') == 'csrfmiddlewaretoken' and attrs.get('value'):
            csrf = attrs['value']
        elif attrs.get('name') == 'gql' and attrs.get('value'):
            gql = attrs['value']
    if not csrf:
        raise DownloadError('twittervideodownloader.com did not return a CSRF token')
    return csrf, gql


class _TwitterAnchors(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.links = []
        self.anchor = None
        self.hidden = 0

    def handle_starttag(self, tag, attrs):
        if tag in ('script', 'style'):
            self.hidden += 1
        if not self.hidden and tag == 'a':
            self.anchor = (dict(reversed(attrs)), [])

    def handle_data(self, data):
        if self.anchor and not self.hidden:
            self.anchor[1].append(data)

    def handle_endtag(self, tag):
        if tag in ('script', 'style'):
            self.hidden = max(0, self.hidden - 1)
        if tag == 'a' and self.anchor and not self.hidden:
            attrs, text = self.anchor
            self.anchor = None
            self.links.append((attrs, ' '.join(text)))


def _twitter_video_downloader_parse(html, options):
    parser = _TwitterAnchors()
    parser.feed(html)
    groups = {}
    for attrs, text in parser.links:
        href = (attrs.get('href') or '').strip()
        if not href:
            continue
        try:
            _url(href)
        except DownloadError:
            continue
        parsed = urlsplit(href)
        if parsed.scheme.lower() != 'https' or not (parsed.hostname or '').lower().endswith('twimg.com'):
            continue
        label = ' '.join((attrs.get('data-filename', ''), text, parsed.path))
        dim_match = re.search(r'(\d{2,5})\s*[xX]\s*(\d{2,5})', label)
        width = int(dim_match[1]) if dim_match else 0
        height = int(dim_match[2]) if dim_match else 0
        media_match = re.search(r'/(?:amplify_video|ext_tw_video|tweet_video)/(\d+)/', parsed.path)
        group_key = media_match[1] if media_match else re.sub(r'\d{2,5}[xX]\d{2,5}', '', parsed.path)
        bucket = groups.setdefault(group_key, [])
        if all(existing[2] != href for existing in bucket):
            bucket.append((height, width, href))

    if not groups:
        raise DownloadError('twittervideodownloader.com returned no downloadable X/Twitter video')

    target = None if options.quality == 'BEST' else int(options.quality)
    results = []
    for index, variants in enumerate(groups.values(), 1):
        ordered = sorted(variants, key=lambda item: (item[0], item[1]), reverse=True)
        if target is None:
            chosen = ordered[0]
        else:
            below = [item for item in ordered if 0 < item[0] <= target]
            chosen = below[0] if below else ordered[-1]
        height, width, url = chosen
        dim_note = f' [{width}x{height}]' if width > 0 and height > 0 else ''
        results.append(MediaItem(url, f'Twitter_X_{index:02d}{dim_note}', 'video', 'direct', index))
    return results


def _twitter(options, cancel, log):
    log('yt-dlp failed for X/Twitter; sending the public post URL to third-party twittervideodownloader.com.')
    browser_ua = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36'
    get_headers = {'User-Agent': browser_ua}
    post_headers = {
        'User-Agent': browser_ua,
        'Origin': 'https://twittervideodownloader.com',
        'Referer': 'https://twittervideodownloader.com/en',
    }
    with _Session() as session:
        with _response('GET', 'https://twittervideodownloader.com/en', cancel, session=session, headers=get_headers) as page:
            csrf, gql = _twitter_video_downloader_tokens(_body(page, cancel))
        payload = {'csrfmiddlewaretoken': csrf, 'tweet': options.url}
        if gql:
            payload['gql'] = gql
        with _response('POST', 'https://twittervideodownloader.com/download', cancel, session=session,
                       data=payload, headers=post_headers) as response:
            return _twitter_video_downloader_parse(_body(response, cancel), options)


def _signature(data):
    if data.startswith(b'\xff\xd8\xff'):
        return 'photo', 'jpg'
    if data.startswith(b'\x89PNG\r\n\x1a\n'):
        return 'photo', 'png'
    if data.startswith((b'GIF87a', b'GIF89a')):
        return 'photo', 'gif'
    if len(data) >= 12 and data[:4] == b'RIFF':
        if data[8:12] == b'WEBP':
            return 'photo', 'webp'
        if data[8:12] == b'WAVE':
            return 'audio', 'wav'
        if data[8:12] == b'AVI ':
            return 'video', 'avi'
    if len(data) >= 12 and data[4:8] == b'ftyp':
        brands = data[8:64]
        if any(brand in brands for brand in (b'avif', b'avis')):
            return 'photo', 'avif'
        if any(brand in brands for brand in (b'heic', b'heix', b'heif', b'mif1')):
            return 'photo', 'heic'
        if data[8:12] in (b'M4A ', b'M4B ', b'F4A '):
            return 'audio', 'm4a'
        return 'video', 'mp4'
    if data.startswith(b'fLaC'):
        return 'audio', 'flac'
    if data.startswith(b'OggS'):
        return ('video', 'ogv') if b'theora' in data else ('audio', 'ogg')
    if data.startswith(b'ID3'):
        return 'audio', 'mp3'
    if len(data) >= 4 and data[0] == 255 and data[1] & 0xE0 == 0xE0:
        if data[1] & 0xF6 == 0xF0:
            return 'audio', 'aac'
        if data[1] & 0x06 and data[2] & 0xF0 not in (0, 0xF0) and data[2] & 0x0C != 0x0C:
            return 'audio', 'mp3'
    if data.startswith(b'\x1aE\xdf\xa3'):
        return 'video', 'webm'
    raise DownloadError('Response is not recognized media (possibly HTML, JSON, or an expired link)')


def _validate_media(data, content_type='', expected=None, extension=None):
    mime = content_type.split(';')[0].strip().lower()
    if mime and not (mime.startswith(('image/', 'video/', 'audio/'))
                     or mime in ('application/octet-stream', 'binary/octet-stream',
                                 'application/ogg', 'application/mp4')):
        raise DownloadError('Server returned a non-media Content-Type')
    kind, ext = _signature(data)
    # MP4/WebM are containers: native m4a/WebM audio may have video-like magic.
    if kind == 'video' and expected == 'audio' and extension in ('m4a', 'webm', 'mp4'):
        kind, ext = 'audio', extension
    elif kind == 'video' and mime.startswith('audio/'):
        kind = 'audio'
        if ext == 'mp4':
            ext = 'm4a'
    if expected and kind != expected:
        raise DownloadError(f'Expected {expected}, but received {kind} media')
    return kind, ext


def _prefix(response, cancel):
    data = bytearray()
    for chunk in response.iter_content(4096):
        _check(cancel)
        data.extend(chunk)
        if len(data) >= 4096:
            break
    _check(cancel)
    return bytes(data)


def _direct_inspect(options, cancel, log):
    with _response('GET', options.url, cancel) as response:
        kind, _ = _validate_media(_prefix(response, cancel), response.headers.get('Content-Type', ''))
    if options.audio_only and kind != 'audio':
        raise DownloadError('Direct links must already contain audio-only media; FFmpeg is not used')
    title = unquote(urlsplit(options.url).path.rsplit('/', 1)[-1]) or 'download'
    return [MediaItem(options.url, Path(title).stem or 'download', kind, 'direct')]


def _number(value):
    return value if isinstance(value, (int, float)) and value >= 0 else 0


def _find_ffmpeg():
    found = shutil.which('ffmpeg')
    if found:
        return found
    if getattr(sys, 'frozen', False):
        candidate = Path(sys.executable).resolve().parent / 'ffmpeg.exe'
        if candidate.is_file():
            return str(candidate)
    return None


def _select_streams(formats, options, log):
    progressive = []
    adaptive_videos = []
    audio_streams = []
    for fmt in formats:
        if not isinstance(fmt, dict) or not fmt.get('url') or not fmt.get('format_id'):
            continue
        protocol = fmt.get('protocol') or urlsplit(fmt['url']).scheme
        if protocol not in ('http', 'https') or fmt.get('has_drm'):
            continue
        try:
            _url(fmt['url'])
        except DownloadError:
            continue
        video = fmt.get('vcodec') not in (None, 'none')
        audio = fmt.get('acodec') not in (None, 'none')
        ext = fmt.get('ext') or ''
        if options.audio_only:
            if audio and fmt.get('vcodec') == 'none' and re.fullmatch(r'[a-zA-Z0-9]{1,10}', ext):
                audio_streams.append(fmt)
        else:
            if audio and fmt.get('vcodec') == 'none' and ext in ('m4a', 'mp4', 'aac'):
                audio_streams.append(fmt)
            elif video and audio and ext == 'mp4':
                progressive.append(fmt)
            elif video and not audio and ext == 'mp4':
                vcodec = str(fmt.get('vcodec') or '').lower()
                if not vcodec.startswith('av01'):
                    adaptive_videos.append(fmt)

    if options.audio_only:
        if not audio_streams:
            raise DownloadError('No native audio-only HTTP stream is available; separate streams/HLS require FFmpeg and are not used')
        return max(audio_streams, key=lambda f: (_number(f.get('abr') or f.get('tbr')), _number(f.get('asr')))), None

    ffmpeg_path = _find_ffmpeg()
    best_m4a = max(audio_streams, key=lambda f: (_number(f.get('abr') or f.get('tbr')), _number(f.get('asr'))), default=None)
    can_merge = bool(ffmpeg_path and best_m4a and adaptive_videos)
    video_pool = progressive + (adaptive_videos if can_merge else [])

    if not video_pool:
        raise DownloadError('No progressive MP4 stream containing both video and audio is available; separate streams/HLS require FFmpeg and are not used')

    known = [f for f in video_pool if _number(f.get('height'))]
    if options.quality == 'BEST':
        selected_height = _number(max(video_pool, key=lambda f: (_number(f.get('height')), _number(f.get('tbr')))).get('height'))
    else:
        target = int(options.quality)
        below = [f for f in known if f['height'] <= target]
        if below:
            selected_height = max(f['height'] for f in below)
        elif known:
            selected_height = min(f['height'] for f in known)
        else:
            selected_height = 0

    progressive_at_height = [f for f in progressive if _number(f.get('height')) == selected_height]
    if progressive_at_height:
        selected = max(progressive_at_height, key=lambda f: _number(f.get('tbr')))
        actual = f"{selected['height']}p" if selected.get('height') else 'unknown height'
        if options.quality == 'BEST':
            log(f'BEST: using best available progressive MP4 ({actual}, audio included), not separate streams.')
        elif selected.get('height') != int(options.quality):
            log(f'Requested {int(options.quality)}p unavailable as progressive MP4; using {actual} without FFmpeg.')
        return selected, None

    if can_merge:
        adaptive_at_height = [f for f in adaptive_videos if _number(f.get('height')) == selected_height] or adaptive_videos
        h264 = [f for f in adaptive_at_height if str(f.get('vcodec') or '').lower().startswith('avc')]
        selected_video = max(h264 or adaptive_at_height, key=lambda f: (_number(f.get('height')), _number(f.get('tbr'))))
        actual = f"{selected_video['height']}p" if selected_video.get('height') else 'unknown height'
        log(f'Muxing {actual} MP4 video + M4A audio via FFmpeg (no progressive stream at {actual}).')
        return selected_video, best_m4a

    raise DownloadError('No progressive MP4 stream containing both video and audio is available; separate streams/HLS require FFmpeg and are not used')


def _select_format(formats, options, log):
    selected, _ = _select_streams(formats, options, log)
    return selected


class _YDLLogger:
    def __init__(self, cancel, log):
        self.cancel, self.log = cancel, log

    def debug(self, message):
        _check(self.cancel)

    def warning(self, message):
        _check(self.cancel)
        self.log('yt-dlp: ' + str(message))

    def error(self, message):
        _check(self.cancel)
        self.log('yt-dlp: ' + str(message))


def _ydl_options(options, cancel, log, hook=None, stage=None) -> Any:
    def selector(context):
        _check(cancel)
        yield _select_format(context.get('formats', []), options, log)
    params = {
        'noplaylist': True, 'quiet': True, 'no_warnings': False,
        'logger': _YDLLogger(cancel, log), 'format': selector,
        'socket_timeout': 15, 'retries': 1, 'extractor_retries': 1,
        'fragment_retries': 0, 'continuedl': False, 'overwrites': False,
        'fixup': 'never', 'postprocessors': [], 'cachedir': False,
        'progress_hooks': [hook] if hook else [lambda _: _check(cancel)],
        'check_formats': False,
    }
    node_path = shutil.which('node')
    if node_path:
        params['js_runtimes'] = {'node': {'path': node_path}}
    if stage is not None:
        params['outtmpl'] = str(stage / 'media.%(ext)s')
    return params


def _entries(info):
    if not isinstance(info, dict):
        raise DownloadError('yt-dlp returned no media')
    if info.get('entries') is not None:
        result = []
        for entry in info['entries']:
            result.extend(_entries(entry))
        if not result:
            raise DownloadError('yt-dlp returned an empty playlist/carousel')
        return result
    return [info]


def _inspect_ytdlp(options, cancel, log):
    with yt_dlp.YoutubeDL(_ydl_options(options, cancel, log)) as ydl:
        info = ydl.extract_info(options.url, download=False)
        _check(cancel)
        result = []
        for index, entry in enumerate(_entries(info), 1):
            _select_format(entry.get('formats') or [entry], options, log)
            result.append(MediaItem(options.url, str(entry.get('title') or f'download {index}'),
                                    'audio' if options.audio_only else 'video', 'ytdlp', index))
        return result


def inspect_media(options: DownloadOptions, cancel: threading.Event,
                  log: Callable[[str], None]) -> list[MediaItem]:
    _check(cancel)
    platform = _platform(options)
    try:
        if platform == 'DIRECT LINK':
            return _direct_inspect(options, cancel, log)
        if platform == 'INSTAGRAM' and not options.audio_only:
            return _instagram(options, cancel, log)
        if platform == 'TWITTER / X' and not options.audio_only:
            try:
                return _inspect_ytdlp(options, cancel, log)
            except DownloadCancelled:
                raise
            except (DownloadError, yt_dlp.utils.DownloadError):
                _check(cancel)
                return _twitter(options, cancel, log)
        return _inspect_ytdlp(options, cancel, log)
    except DownloadError:
        raise
    except Exception as exc:
        _check(cancel)
        raise DownloadError(f'Cannot inspect media: {exc}') from exc


def _safe_name(title):
    name = re.sub(r'[<>:"/\\|?*\x00-\x1f\x7f]', '_', str(title))
    name = name.strip(' .')[:120].rstrip(' .') or 'download'
    if re.match(r'^(CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\.|$)', name, re.IGNORECASE):
        name = '_' + name
    return name


def _publish(stage, destination, title, extension, cancel):
    name = _safe_name(title)
    # Exclusive reservation plus copy is portable to Windows and never replaces
    # an existing user file. Remove the reservation if copying/cancellation fails.
    for index in range(1, 10001):
        _check(cancel)
        suffix = '' if index == 1 else f' ({index})'
        target = destination / f'{name}{suffix}.{extension}'
        try:
            output = target.open('xb')
        except FileExistsError:
            continue
        try:
            with output, stage.open('rb') as source:
                while chunk := source.read(1024 * 1024):
                    _check(cancel)
                    output.write(chunk)
            _check(cancel)
        except BaseException:
            target.unlink(missing_ok=True)
            raise
        return target
    raise DownloadError('Too many files with the same name in the destination')


def _download_direct(options, item, stage, cancel, report, log):
    if options.audio_only and item.kind != 'audio':
        raise DownloadError('Cannot extract audio from a direct media link without FFmpeg')
    if options.quality != 'BEST' and item.kind == 'video':
        log('Direct media: saving supplied stream; resolution cannot be changed without transcoding.')
    path = stage / 'media.part'
    with _response('GET', item.url, cancel) as response:
        if response.status_code != 200:
            raise DownloadError(f'Full media download requires HTTP 200; received HTTP {response.status_code}')
        mime = response.headers.get('Content-Type', '')
        try:
            total = int(response.headers.get('Content-Length', 0))
        except ValueError:
            total = 0
        downloaded = 0
        prefix = bytearray()
        with path.open('xb') as output:
            for chunk in response.iter_content(64 * 1024):
                _check(cancel)
                if not chunk:
                    continue
                if len(prefix) < 4096:
                    prefix.extend(chunk[:4096 - len(prefix)])
                    # Accumulate the same bounded prefix used by inspection so
                    # split headers are safe, but reject errors before the tail.
                    if len(prefix) == 4096:
                        _validate_media(bytes(prefix), mime, item.kind)
                output.write(chunk)
                downloaded += len(chunk)
                report(min(99, int(downloaded * 100 / total)) if total > 0 else 0)
        _check(cancel)
        # Compressed Content-Length describes wire bytes, not iter_content output.
        if total > 0 and not response.headers.get('Content-Encoding') and downloaded != total:
            raise DownloadError('Incomplete media response (Content-Length mismatch)')
        _, extension = _validate_media(bytes(prefix), mime, item.kind)
    return path, extension


def _download_ytdlp_single(ydl, entry, fmt, stage, cancel):
    download_info: Any = dict(entry)
    download_info.pop('requested_formats', None)
    download_info.pop('requested_downloads', None)
    download_info.update(fmt)
    ydl.process_info(download_info)
    _check(cancel)
    path = Path(ydl.prepare_filename(download_info))
    if path.parent.resolve() != stage.resolve() or not path.is_file():
        raise DownloadError('yt-dlp did not produce the expected media file')
    return path


def _merge_ffmpeg(video_path: Path, audio_path: Path, output_path: Path, cancel):
    _check(cancel)
    ffmpeg_path = _find_ffmpeg()
    if not ffmpeg_path:
        raise DownloadError('FFmpeg is required to merge video and audio streams')
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    result = subprocess.run(
        [
            ffmpeg_path, '-y', '-loglevel', 'error',
            '-i', str(video_path), '-i', str(audio_path),
            '-c', 'copy', '-movflags', '+faststart', str(output_path),
        ],
        capture_output=True,
        text=True,
        creationflags=flags,
        timeout=120,
    )
    _check(cancel)
    if result.returncode != 0 or not output_path.is_file():
        detail = (result.stderr or '').strip() or f'exit code {result.returncode}'
        raise DownloadError(f'FFmpeg merge failed: {detail}')


def _download_ytdlp(options, item, stage, cancel, report, log):
    phase_start = 0
    phase_span = 100

    def hook(status):
        _check(cancel)
        total = status.get('total_bytes') or status.get('total_bytes_estimate') or 0
        done = status.get('downloaded_bytes') or 0
        pct = (done * phase_span / total) if total else 0
        report(min(99, int(phase_start + pct)))

    with yt_dlp.YoutubeDL(_ydl_options(options, cancel, log, hook, stage)) as ydl:
        info = ydl.extract_info(item.url, download=False)
        _check(cancel)
        entries = _entries(info)
        if not 1 <= item.index <= len(entries):
            raise DownloadError('Media carousel changed since inspection; inspect again')
        entry = entries[item.index - 1]
        selected_video, selected_audio = _select_streams(entry.get('formats') or [entry], options, log)
        if selected_audio is None:
            path = _download_ytdlp_single(ydl, entry, selected_video, stage, cancel)
            with path.open('rb') as source:
                _validate_media(source.read(4096), expected=item.kind, extension=selected_video['ext'])
            return path, selected_video['ext']

        phase_span = 70
        video_raw = _download_ytdlp_single(ydl, entry, selected_video, stage, cancel)
        video_path = stage / f'video.{selected_video["ext"]}'
        video_raw.replace(video_path)
        with video_path.open('rb') as source:
            _validate_media(source.read(4096), expected='video', extension=selected_video['ext'])

        phase_start = 70
        phase_span = 25
        audio_raw = _download_ytdlp_single(ydl, entry, selected_audio, stage, cancel)
        audio_path = stage / f'audio.{selected_audio["ext"]}'
        audio_raw.replace(audio_path)
        with audio_path.open('rb') as source:
            _validate_media(source.read(4096), expected='audio', extension=selected_audio['ext'])

        report(96)
        merged_path = stage / 'merged.mp4'
        _merge_ffmpeg(video_path, audio_path, merged_path, cancel)
        with merged_path.open('rb') as source:
            _validate_media(source.read(4096), expected='video', extension='mp4')
        return merged_path, 'mp4'


def normalize_trim_range(duration_ms: int, start_ms: int, end_ms: int) -> tuple[int, int]:
    """Clamp and validate a video trim range with at least a 500ms clip span."""
    if duration_ms <= 0:
        raise DownloadError('Invalid video duration for trimming')
    min_span = min(500, duration_ms)
    clamped_start = max(0, min(int(start_ms), duration_ms - min_span))
    clamped_end = max(min_span, min(int(end_ms), duration_ms))
    if clamped_end - clamped_start < min_span:
        clamped_end = min(duration_ms, clamped_start + min_span)
        clamped_start = max(0, clamped_end - min_span)
    return clamped_start, clamped_end


def publish_staged_file(stage_path: Path, destination: Path, title: str, extension: str, cancel: threading.Event) -> Path:
    """Publish a staged local file uniquely into destination without overwriting existing files."""
    _check(cancel)
    dest = Path(destination)
    dest.mkdir(parents=True, exist_ok=True)
    return _publish(Path(stage_path), dest, title, extension.lstrip('.') or 'mp4', cancel)


def _run_ffmpeg(cmd: list[str], cancel: threading.Event, label: str = 'FFmpeg') -> None:
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, creationflags=flags)
    stderr_out = ''
    try:
        while True:
            if cancel.is_set():
                proc.terminate()
                try:
                    proc.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    proc.kill()
                raise DownloadCancelled(f'{label} dibatalkan')
            ret = proc.poll()
            if ret is not None:
                _, stderr_out = proc.communicate()
                break
            time.sleep(0.15)
    except BaseException:
        if proc.poll() is None:
            proc.kill()
        raise
    _check(cancel)
    if proc.returncode != 0:
        detail = (stderr_out or '').strip() or f'exit code {proc.returncode}'
        raise DownloadError(f'{label} failed: {detail}')


def _has_audio_stream(ffmpeg_path: str, source: Path) -> bool:
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    res = subprocess.run(
        [ffmpeg_path, '-hide_banner', '-i', str(source)],
        capture_output=True, text=True, creationflags=flags, timeout=15,
    )
    return bool(re.search(r'Stream\s+#0:.*:\s+Audio:', res.stderr or ''))


def extract_timeline_thumbnails(input_path: Path, output_dir: Path, duration_ms: int, count: int = 12) -> list[Path]:
    """Generate small JPEG thumbnails across a video for the visual timeline."""
    ffmpeg_path = _find_ffmpeg()
    source = Path(input_path)
    if not ffmpeg_path or not source.is_file() or duration_ms <= 0:
        return []
    safe_count = max(4, min(int(count), 16))
    fps = safe_count / max(0.5, duration_ms / 1000.0)
    out = Path(output_dir)
    out.mkdir(parents=True, exist_ok=True)
    pattern = str(out / 'thumb_%03d.jpg')
    flags = getattr(subprocess, 'CREATE_NO_WINDOW', 0)
    subprocess.run(
        [
            ffmpeg_path, '-y', '-loglevel', 'error',
            '-i', str(source), '-vf', f'fps={fps:.5f},scale=140:-1',
            '-frames:v', str(safe_count), pattern,
        ],
        capture_output=True, text=True, creationflags=flags, timeout=25,
    )
    return sorted(out.glob('thumb_*.jpg'))


def trim_video(
    input_path: Path,
    destination: Path,
    start_ms: int,
    end_ms: int,
    cancel: threading.Event,
    progress: Callable[[int, str], None],
    log: Callable[[str], None],
    title: str | None = None,
) -> Path:
    """Trim a local video file accurately to [start_ms, end_ms] using FFmpeg."""
    _check(cancel)
    source = Path(input_path)
    if not source.is_file():
        raise DownloadError('Video file for trimming was not found')
    ffmpeg_path = _find_ffmpeg()
    if not ffmpeg_path:
        raise DownloadError('FFmpeg is required to trim videos. Install FFmpeg or save the full video.')
    start = max(0, int(start_ms))
    end = int(end_ms)
    if end - start < 200:
        raise DownloadError('Trim duration is too short (minimum 0.2s)')

    dest_dir = Path(destination)
    dest_dir.mkdir(parents=True, exist_ok=True)
    base_title = title or f'{source.stem}_trim'
    start_sec = f'{start / 1000:.3f}'
    dur_sec = f'{(end - start) / 1000:.3f}'
    log(f'Trimming video [{start / 1000:.1f}s - {end / 1000:.1f}s] via FFmpeg...')
    progress(10, f'Memotong video ({start / 1000:.1f}s - {end / 1000:.1f}s)...')

    with tempfile.TemporaryDirectory(prefix='.trim-', suffix='.part', dir=dest_dir) as folder:
        temp_out = Path(folder) / 'trimmed.mp4'
        cmd = [
            ffmpeg_path, '-y', '-loglevel', 'error',
            '-ss', start_sec, '-i', str(source), '-t', dur_sec,
            '-c:v', 'libx264', '-preset', 'veryfast', '-crf', '18',
            '-c:a', 'aac', '-b:a', '192k', '-movflags', '+faststart',
            str(temp_out),
        ]
        _run_ffmpeg(cmd, cancel, 'FFmpeg trim')
        if not temp_out.is_file() or temp_out.stat().st_size == 0:
            raise DownloadError('FFmpeg trim produced an empty file')
        progress(90, 'Menyimpan hasil potongan...')
        final = _publish(temp_out, dest_dir, base_title, 'mp4', cancel)
        log(f'Saved trimmed video: {final.name}')
        progress(100, f'Tersimpan {final.name}')
        return final


def export_timeline(
    input_path: Path,
    destination: Path,
    segments: list[tuple[int, int]],
    cancel: threading.Event,
    progress: Callable[[int, str], None],
    log: Callable[[str], None],
    title: str | None = None,
) -> Path:
    """Export one or more kept timeline segments concatenated into a single MP4 via FFmpeg."""
    _check(cancel)
    if not segments:
        raise DownloadError('Minimal 1 segmen video harus dipertahankan')
    cleaned = [(max(0, int(s)), int(e)) for s, e in segments]
    for s, e in cleaned:
        if e - s < 200:
            raise DownloadError('Durasi klip terlalu pendek (minimal 0.2 detik)')
    if len(cleaned) == 1:
        return trim_video(input_path, destination, cleaned[0][0], cleaned[0][1], cancel, progress, log, title=title)

    source = Path(input_path)
    if not source.is_file():
        raise DownloadError('Video file for timeline export was not found')
    ffmpeg_path = _find_ffmpeg()
    if not ffmpeg_path:
        raise DownloadError('FFmpeg is required to export edited timelines. Install FFmpeg or save the full video.')

    dest_dir = Path(destination)
    dest_dir.mkdir(parents=True, exist_ok=True)
    base_title = title or f'{source.stem}_edit'
    has_audio = _has_audio_stream(ffmpeg_path, source)

    parts = []
    concat_inputs = []
    for idx, (s, e) in enumerate(cleaned):
        start_s, end_s = f'{s / 1000:.3f}', f'{e / 1000:.3f}'
        parts.append(f'[0:v]trim=start={start_s}:end={end_s},setpts=PTS-STARTPTS[v{idx}]')
        concat_inputs.append(f'[v{idx}]')
        if has_audio:
            parts.append(f'[0:a]atrim=start={start_s}:end={end_s},asetpts=PTS-STARTPTS[a{idx}]')
            concat_inputs.append(f'[a{idx}]')

    n = len(cleaned)
    if has_audio:
        parts.append(''.join(concat_inputs) + f'concat=n={n}:v=1:a=1[outv][outa]')
    else:
        parts.append(''.join(concat_inputs) + f'concat=n={n}:v=1:a=0[outv]')
    filter_complex = ';'.join(parts)

    log(f'Mengekspor {n} segmen video ({sum(e - s for s, e in cleaned) / 1000:.1f}s) via FFmpeg...')
    progress(15, f'Menggabungkan {n} segmen video...')

    with tempfile.TemporaryDirectory(prefix='.edit-', suffix='.part', dir=dest_dir) as folder:
        temp_out = Path(folder) / 'edited.mp4'
        cmd = [
            ffmpeg_path, '-y', '-loglevel', 'error',
            '-i', str(source), '-filter_complex', filter_complex,
            '-map', '[outv]',
        ]
        if has_audio:
            cmd.extend(['-map', '[outa]', '-c:a', 'aac', '-b:a', '192k'])
        cmd.extend(['-c:v', 'libx264', '-preset', 'veryfast', '-crf', '18', '-movflags', '+faststart', str(temp_out)])
        _run_ffmpeg(cmd, cancel, 'FFmpeg timeline export')
        if not temp_out.is_file() or temp_out.stat().st_size == 0:
            raise DownloadError('FFmpeg timeline export produced an empty file')
        progress(90, 'Menyimpan hasil edit timeline...')
        final = _publish(temp_out, dest_dir, base_title, 'mp4', cancel)
        log(f'Saved edited video: {final.name}')
        progress(100, f'Tersimpan {final.name}')
        return final


def download_media(options: DownloadOptions, items: list[MediaItem], cancel: threading.Event,
                   progress: Callable[[int, str], None], log: Callable[[str], None]) -> list[Path]:
    _check(cancel)
    _platform(options)
    if not items:
        raise DownloadError('No media selected')
    for item in items:
        _url(item.url)
        if item.source not in ('direct', 'ytdlp') or item.kind not in ('photo', 'video', 'audio') or item.index < 1:
            raise DownloadError('Invalid media item')
    destination = Path(options.destination)
    results = []
    try:
        destination.mkdir(parents=True, exist_ok=True)
        progress(0, 'Starting download')
        for index, item in enumerate(items):
            _check(cancel)
            def report(percent, index=index, item=item):
                _check(cancel)
                progress(min(99, int((index * 100 + percent) / len(items))),
                         f'{index + 1}/{len(items)}: {item.title}')
            with tempfile.TemporaryDirectory(prefix='.download-', suffix='.part', dir=destination) as folder:
                stage = Path(folder)
                handler = _download_direct if item.source == 'direct' else _download_ytdlp
                path, extension = handler(options, item, stage, cancel, report, log)
                _check(cancel)
                final = _publish(path, destination, item.title, extension, cancel)
            results.append(final)
            log(f'Saved {final.name}')
            progress(int((index + 1) * 100 / len(items)), f'Saved {final.name}')
        return results
    except DownloadError:
        raise
    except Exception as exc:
        _check(cancel)
        raise DownloadError(f'Download failed: {exc}') from exc
