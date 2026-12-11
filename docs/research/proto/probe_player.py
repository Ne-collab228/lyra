#!/usr/bin/env python3
"""Probe /youtubei/v1/player with different InnerTube clients (no login) and try
to download the first ~500 KB of the best audio format. stdlib only.
Usage: python3 probe_player.py [videoId ...]"""
import json, sys, urllib.request, urllib.error, re

UA_WEB = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0'
CLIENTS = {
 'visionos': dict(host='www.youtube.com', ctx={'clientName':'VISIONOS','clientVersion':'1.02','deviceMake':'Apple','deviceModel':'RealityDevice17,1','osName':'visionOS','osVersion':'26.5.23O471','userAgent':'Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15'}, cn=101),
 'android_vr': dict(host='www.youtube.com', ctx={'clientName':'ANDROID_VR','clientVersion':'1.65.10','deviceMake':'Oculus','deviceModel':'Quest 3','androidSdkVersion':32,'osName':'Android','osVersion':'12L','userAgent':'com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip'}, cn=28),
 'ios': dict(host='www.youtube.com', ctx={'clientName':'IOS','clientVersion':'21.26.4','deviceMake':'Apple','deviceModel':'iPhone16,2','osName':'iPhone','osVersion':'18.3.2.22D82','userAgent':'com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)'}, cn=5),
 'android': dict(host='www.youtube.com', ctx={'clientName':'ANDROID','clientVersion':'21.26.364','androidSdkVersion':30,'osName':'Android','osVersion':'11','userAgent':'com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip'}, cn=3),
 'android_music': dict(host='music.youtube.com', ctx={'clientName':'ANDROID_MUSIC','clientVersion':'7.27.52','androidSdkVersion':30,'osName':'Android','osVersion':'11','userAgent':'com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11) gzip'}, cn=21),
 'tv_samsung': dict(host='www.youtube.com', ctx={'clientName':'TVHTML5','clientVersion':'5.20260707','deviceMake':'Samsung','deviceModel':'UKS9800','osName':'Tizen','osVersion':'2.4.0','userAgent':'Mozilla/5.0 (SMART-TV; Linux; Tizen 2.4.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/2.4.0 TV Safari/538.1'}, cn=7),
 'tv': dict(host='www.youtube.com', ctx={'clientName':'TVHTML5','clientVersion':'7.20260707.07.00','userAgent':'Mozilla/5.0 (ChromiumStylePlatform) Cobalt/25.lts.30.1034943-gold (unlike Gecko), Unknown_TV_Unknown_0/Unknown (Unknown, Unknown)'}, cn=7),
 'tv_embedded': dict(host='www.youtube.com', ctx={'clientName':'TVHTML5_SIMPLY_EMBEDDED_PLAYER','clientVersion':'2.0','userAgent':UA_WEB}, cn=85, third={'embedUrl':'https://www.youtube.com/'}),
 'web_remix': dict(host='music.youtube.com', ctx={'clientName':'WEB_REMIX','clientVersion':'1.20261207.01.00','userAgent':UA_WEB}, cn=67),
 'web': dict(host='www.youtube.com', ctx={'clientName':'WEB','clientVersion':'2.20261207.00.00','userAgent':UA_WEB}, cn=1),
 'mweb': dict(host='www.youtube.com', ctx={'clientName':'MWEB','clientVersion':'2.20261207.05.00','userAgent':'Mozilla/5.0 (iPad; CPU OS 16_7_10 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1'}, cn=2),
 'web_embedded': dict(host='www.youtube.com', ctx={'clientName':'WEB_EMBEDDED_PLAYER','clientVersion':'1.20261207.00.00','userAgent':UA_WEB}, cn=56, third={'embedUrl':'https://www.youtube.com/'}),
}

VISITOR = None
def get_visitor_data():
    """visitorData is REQUIRED now: without it every /player call from a datacenter IP gets
    'Sign in to confirm you're not a bot'. Source: responseContext.visitorData of any InnerTube call."""
    global VISITOR
    if VISITOR: return VISITOR
    st, j = post('https://music.youtube.com/youtubei/v1/visitor_id?prettyPrint=false',
                 {'context': {'client': {'clientName': 'WEB_REMIX', 'clientVersion': '1.20261207.01.00', 'hl': 'en', 'gl': 'US'}}},
                 {'Content-Type': 'application/json', 'User-Agent': UA_WEB, 'Origin': 'https://music.youtube.com'})
    import urllib.parse
    VISITOR = urllib.parse.unquote((j.get('responseContext') or {}).get('visitorData') or '')
    return VISITOR

def post(url, body, headers):
    req = urllib.request.Request(url, json.dumps(body).encode(), headers, method='POST')
    try:
        with urllib.request.urlopen(req, timeout=25) as r:
            return r.status, json.load(r)
    except urllib.error.HTTPError as e:
        return e.code, {'error': e.read()[:200].decode('utf8','replace')}
    except Exception as e:
        return 0, {'error': repr(e)}

def fetch_range(url, ua, n=500*1024, extra=None):
    h = {'User-Agent': ua, 'Range': f'bytes=0-{n-1}'}
    h.update(extra or {})
    req = urllib.request.Request(url, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            data = r.read(n)
            return r.status, len(data), r.headers.get('Content-Type')
    except urllib.error.HTTPError as e:
        return e.code, 0, None
    except Exception as e:
        return 0, 0, repr(e)

def probe(name, vid):
    c = CLIENTS[name]
    ctx = dict(c['ctx'], hl='en', gl='US', visitorData=get_visitor_data())
    body = {'context': {'client': ctx}, 'videoId': vid, 'contentCheckOk': True, 'racyCheckOk': True,
            'playbackContext': {'contentPlaybackContext': {'html5Preference': 'HTML5_PREF_WANTS'}}}
    if 'third' in c: body['context']['thirdParty'] = c['third']
    h = {'Content-Type':'application/json','User-Agent':ctx['userAgent'],'Origin':'https://'+c['host'],
         'X-YouTube-Client-Name':str(c['cn']),'X-YouTube-Client-Version':ctx['clientVersion'],'X-Goog-Visitor-Id':ctx['visitorData']}
    st, j = post(f"https://{c['host']}/youtubei/v1/player?prettyPrint=false", body, h)
    ps = j.get('playabilityStatus', {})
    sd = j.get('streamingData', {})
    fm = (sd.get('adaptiveFormats') or []) + (sd.get('formats') or [])
    aud = [f for f in fm if f.get('mimeType','').startswith('audio/')]
    direct = [f for f in aud if f.get('url')]
    cipher = [f for f in aud if f.get('signatureCipher')]
    res = dict(client=name, http=st, status=ps.get('status'), reason=(ps.get('reason') or '')[:60],
               audio=len(aud), direct=len(direct), cipher=len(cipher),
               sabr=bool(sd.get('serverAbrStreamingUrl')), hls=bool(sd.get('hlsManifestUrl')))
    if direct:
        best = max(direct, key=lambda f: f.get('bitrate', 0))
        url = best['url']
        res['itag'] = best.get('itag'); res['mime'] = best['mimeType'][:30]; res['has_n'] = 'n=' in url; res['has_pot'] = 'pot=' in url
        res['dl'] = fetch_range(url, ctx['userAgent'])
    elif sd.get('hlsManifestUrl'):
        res['hls_url'] = sd['hlsManifestUrl'][:80]
    return res

if __name__ == '__main__':
    vids = sys.argv[1:] or ['dQw4w9WgXcQ', 'fJ9rUzIMcZQ']
    for v in vids:
        print('==', v)
        for n in CLIENTS:
            print(json.dumps(probe(n, v), ensure_ascii=False))
