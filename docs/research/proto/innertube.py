#!/usr/bin/env python3
"""Minimal YouTube Music InnerTube client (guest, no login). stdlib only.
Checks: search, search suggestions, next (radio RDAMVM<id>), home, moods&genres,
new releases, charts + stream URL resolution with client fallback chain.
Run: python3 -I innertube.py"""
import json, sys, urllib.request, urllib.error, time
sys.path.insert(0, __file__.rsplit('/', 1)[0])
from probe_player import CLIENTS, fetch_range

WEB_REMIX_VER = '1.20261207.01.00'
UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0'
BASE = 'https://music.youtube.com/youtubei/v1/'

class YTM:
    def __init__(self, hl='en', gl='US'):
        self.hl, self.gl, self.visitor = hl, gl, None
    def ctx(self):
        c = {'clientName': 'WEB_REMIX', 'clientVersion': WEB_REMIX_VER, 'hl': self.hl, 'gl': self.gl}
        if self.visitor: c['visitorData'] = self.visitor
        return {'client': c}
    def call(self, ep, body=None):
        body = dict(body or {}); body['context'] = self.ctx()
        h = {'Content-Type': 'application/json', 'User-Agent': UA, 'Origin': 'https://music.youtube.com',
             'Referer': 'https://music.youtube.com/', 'X-Goog-Visitor-Id': self.visitor or '',
             'X-YouTube-Client-Name': '67', 'X-YouTube-Client-Version': WEB_REMIX_VER}
        if not self.visitor: h.pop('X-Goog-Visitor-Id')
        req = urllib.request.Request(BASE + ep + '?prettyPrint=false', json.dumps(body).encode(), h, method='POST')
        try:
            with urllib.request.urlopen(req, timeout=25) as r:
                j = json.load(r)
        except urllib.error.HTTPError as e:
            j = {'_http_error': e.code, '_body': e.read()[:300].decode('utf8', 'replace')}
        self.visitor = self.visitor or j.get('responseContext', {}).get('visitorData')
        return j

def walk(o, key):
    """yield all values under dict key `key` anywhere in the tree"""
    if isinstance(o, dict):
        for k, v in o.items():
            if k == key: yield v
            yield from walk(v, key)
    elif isinstance(o, list):
        for v in o: yield from walk(v, key)

def runs(t): return ''.join(r.get('text', '') for r in (t or {}).get('runs', []))

def parse_mrlir(r):
    """musicResponsiveListItemRenderer -> dict (song/video/album/artist/playlist rows)"""
    cols = r.get('flexColumns', [])
    t = [runs(c['musicResponsiveListItemFlexColumnRenderer']['text']) for c in cols]
    vid = (r.get('playlistItemData') or {}).get('videoId')
    if not vid:
        for e in walk(r, 'watchEndpoint'):
            vid = e.get('videoId'); break
    bid = r.get('navigationEndpoint', {}).get('browseEndpoint', {}).get('browseId')
    return {'title': t[0] if t else None, 'sub': t[1] if len(t) > 1 else None, 'videoId': vid, 'browseId': bid}

def parse_mtrir(r):
    """musicTwoRowItemRenderer (home shelves, albums, playlists)"""
    ne = r.get('navigationEndpoint', {})
    return {'title': runs(r.get('title')), 'sub': runs(r.get('subtitle')),
            'browseId': ne.get('browseEndpoint', {}).get('browseId'),
            'videoId': ne.get('watchEndpoint', {}).get('videoId'),
            'playlistId': ne.get('watchPlaylistEndpoint', {}).get('playlistId')}

def parse_ptvr(r):
    """playlistPanelVideoRenderer (next / radio queue)"""
    return {'videoId': r.get('videoId'), 'title': runs(r.get('title')), 'artist': runs(r.get('longBylineText')),
            'len': (r.get('lengthText') or {}).get('runs', [{}])[0].get('text')}

def pr(label, ok, extra=''):
    print(f"[{'OK ' if ok else 'FAIL'}] {label} {extra}")

def resolve_stream(vid, order=('visionos', 'android_vr', 'ios', 'android')):
    """Fallback chain; returns (client, format dict, ua) of first client with direct audio URL that downloads."""
    from probe_player import post
    for name in order:
        c = CLIENTS[name]; ctx = dict(c['ctx'], hl='en', gl='US')
        body = {'context': {'client': ctx}, 'videoId': vid, 'contentCheckOk': True, 'racyCheckOk': True}
        h = {'Content-Type': 'application/json', 'User-Agent': ctx['userAgent'], 'Origin': 'https://' + c['host'],
             'X-YouTube-Client-Name': str(c['cn']), 'X-YouTube-Client-Version': ctx['clientVersion']}
        st, j = post(f"https://{c['host']}/youtubei/v1/player?prettyPrint=false", body, h)
        sd = j.get('streamingData', {})
        aud = [f for f in sd.get('adaptiveFormats', []) if f.get('mimeType', '').startswith('audio/') and f.get('url')]
        if not aud: continue
        best = max(aud, key=lambda f: f.get('bitrate', 0))
        code, n, _ = fetch_range(best['url'], ctx['userAgent'])
        if code in (200, 206) and n > 0:
            return name, best, ctx['userAgent'], j
    return None, None, None, None

if __name__ == '__main__':
    y = YTM()
    j = y.call('search', {'query': 'daft punk one more time'})
    songs = [parse_mrlir(r) for r in walk(j, 'musicResponsiveListItemRenderer')]
    pr('search', len(songs) > 0, f'{len(songs)} rows; first={songs[0] if songs else None}')
    # filtered search. Old suffix 'AWoMEA4QChADEAQQCRAF' (ytmusicapi) returns 0 rows for guests now;
    # chip params taken from the guest response itself have suffix 'AWoIEAQQBRAVEBE%3D'.
    chips = {runs(c.get('text')): c['navigationEndpoint']['searchEndpoint']['params'] for c in walk(j, 'chipCloudChipRenderer')}
    pr('search chips (guest)', True, str(list(chips)))
    songs = []
    for label, params in (('songs', 'EgWKAQIIAWoIEAQQBRAVEBE%3D'), ('videos', chips.get('Videos', 'EgWKAQIQAWoIEAQQBRAVEBE%3D'))):
        j = y.call('search', {'query': 'daft punk one more time', 'params': params})
        songs = [parse_mrlir(r) for r in walk(j, 'musicResponsiveListItemRenderer')]
        pr(f'search filter={label}', len(songs) > 0, f'{len(songs)} rows; first={songs[0] if songs else None}')
        if songs: break
    vid = next((s['videoId'] for s in songs if s['videoId']), None)
    j = y.call('music/get_search_suggestions', {'input': 'daft p'})
    sug = [runs(s['searchSuggestionRenderer']['suggestion']) for s in walk(j, 'searchSuggestionsSectionRenderer') for s in s['contents'] if 'searchSuggestionRenderer' in s]
    pr('suggestions', bool(sug), str(sug[:4]))
    j = y.call('next', {'videoId': vid, 'playlistId': 'RDAMVM' + vid, 'params': 'wAEB', 'isAudioOnly': True, 'tunerSettingValue': 'AUTOMIX_SETTING_NORMAL'})
    q = [parse_ptvr(r) for r in walk(j, 'playlistPanelVideoRenderer')]
    pr('next radio RDAMVM', len(q) > 1, f'{len(q)} tracks: {[x["title"] for x in q[:4]]}')
    lyr = [t['endpoint']['browseEndpoint']['browseId'] for t in walk(j, 'tabRenderer') if 'browseEndpoint' in t.get('endpoint', {})]
    pr('next tabs (lyrics/related browseIds)', bool(lyr), str(lyr))
    j = y.call('browse', {'browseId': 'FEmusic_home'})
    sh = [runs(s.get('header', {}).get('musicCarouselShelfBasicHeaderRenderer', {}).get('title')) for s in walk(j, 'musicCarouselShelfRenderer')]
    pr('home guest', len(sh) > 0, f'{len(sh)} shelves: {sh[:5]}')
    j = y.call('browse', {'browseId': 'FEmusic_moods_and_genres'})
    mg = [runs(b['buttonText']) if 'buttonText' in b else b for b in walk(j, 'musicNavigationButtonRenderer')]
    pr('moods_and_genres', len(mg) > 0, f'{len(mg)} items: {mg[:6]}')
    j = y.call('browse', {'browseId': 'FEmusic_new_releases'})
    pr('new_releases landing', 'contents' in j, str([runs(b['buttonText']) for b in walk(j, 'musicNavigationButtonRenderer')][:6]))
    j = y.call('browse', {'browseId': 'FEmusic_new_releases_albums'})
    al = [parse_mtrir(r) for r in walk(j, 'musicTwoRowItemRenderer')]
    pr('new_releases_albums', len(al) > 0, f'{len(al)}: {al[:1]}')
    j = y.call('browse', {'browseId': 'FEmusic_charts'})
    pr('charts', 'contents' in j, f"{len(list(walk(j,'musicCarouselShelfRenderer')))} shelves")
    for bid in ('FEmusic_liked_videos', 'FEmusic_history', 'FEmusic_library_landing'):
        j = y.call('browse', {'browseId': bid})
        pr(f'{bid} (guest)', True, 'keys=' + ','.join(list(j.keys())[:5]) + ' ' + json.dumps(j.get('contents', j.get('error', '')))[:140])
    cl, fmt, ua, pj = resolve_stream(vid)
    if cl:
        pr('stream', True, f"client={cl} itag={fmt['itag']} {fmt['mimeType']} bitrate={fmt['bitrate']} contentLength={fmt.get('contentLength')} loudnessDb={pj.get('playerConfig',{}).get('audioConfig',{}).get('loudnessDb')}")
    else:
        pr('stream', False)
