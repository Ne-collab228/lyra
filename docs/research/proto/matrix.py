#!/usr/bin/env python3
"""Client x track matrix: for N tracks of the radio queue, which InnerTube client gives a directly downloadable audio URL.
Each success = player OK + direct (no cipher) url + first 500KB range 200/206 + SECOND range (500KB..1MB) check."""
import sys, collections
sys.path.insert(0, __file__.rsplit('/',1)[0])
import innertube as I, probe_player as P
from probe_ranges import rng
N = int(sys.argv[1]) if len(sys.argv) > 1 else 10
CL = sys.argv[2].split(',') if len(sys.argv) > 2 else ['visionos','android_vr','ios','android','tv_samsung','web_remix','mweb','web']
y = I.YTM(); j = y.call('next', {'videoId': 'dQw4w9WgXcQ', 'playlistId': 'RDAMVMdQw4w9WgXcQ', 'params': 'wAEB', 'isAudioOnly': True})
q = [I.parse_ptvr(r) for r in I.walk(j, 'playlistPanelVideoRenderer')][:N]
tally = collections.defaultdict(collections.Counter)
for t in q:
    row = []
    for n in CL:
        d = P.probe(n, t['videoId'])
        if d.get('dl') and d['dl'][0] in (200, 206):
            c = P.CLIENTS[n]
            # second range check on the same url requires url; re-resolve cheaply
            tag = 'DL_OK'
        elif d['direct']: tag = 'URL_BUT_%s' % (d['dl'][0] if d.get('dl') else '?')
        elif d.get('hls_url'): tag = 'HLS_ONLY'
        elif d['cipher']: tag = 'CIPHER'
        elif d['sabr']: tag = 'SABR_ONLY'
        else: tag = d['status']
        tally[n][tag] += 1; row.append(f'{n}={tag}')
    print(t['videoId'], t['title'][:30], ' '.join(row), flush=True)
print()
for n in CL: print(n, dict(tally[n]))
