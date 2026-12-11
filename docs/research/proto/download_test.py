#!/usr/bin/env python3
"""Full-file download test: whole file in one GET vs 1MB / 10MB Range chunks; itag 140 vs 251; URL expiry.
Usage: python3 -I download_test.py <videoId> [client]"""
import sys, time, urllib.request, urllib.error, urllib.parse, hashlib
sys.path.insert(0, __file__.rsplit('/',1)[0])
import probe_player as P
vid = sys.argv[1] if len(sys.argv) > 1 else 'dQw4w9WgXcQ'
name = sys.argv[2] if len(sys.argv) > 2 else 'visionos'
c = P.CLIENTS[name]; ctx = dict(c['ctx'], hl='en', gl='US', visitorData=P.get_visitor_data())
h = {'Content-Type':'application/json','User-Agent':ctx['userAgent'],'Origin':'https://'+c['host'],'X-YouTube-Client-Name':str(c['cn']),'X-YouTube-Client-Version':ctx['clientVersion'],'X-Goog-Visitor-Id':ctx['visitorData']}
st, j = P.post(f"https://{c['host']}/youtubei/v1/player?prettyPrint=false", {'context':{'client':ctx},'videoId':vid,'contentCheckOk':True,'racyCheckOk':True}, h)
sd = j['streamingData']; print('expiresInSeconds', sd.get('expiresInSeconds'))
fm = [f for f in sd['adaptiveFormats'] if f['mimeType'].startswith('audio/') and f.get('url')]
for f in fm: print(' itag',f['itag'],f['mimeType'],'bitrate',f['bitrate'],'avg',f.get('averageBitrate'),'size',f['contentLength'],'q',f.get('audioQuality'),'sr',f.get('audioSampleRate'),'loud',f.get('loudnessDb'),'dur',f['approxDurationMs'])
exp = urllib.parse.parse_qs(urllib.parse.urlparse(fm[0]['url']).query)['expire'][0]
print('expire', exp, 'in', int(exp)-int(time.time()), 's')
def full(u, ua):
    t=time.time(); req=urllib.request.Request(u,headers={'User-Agent':ua})
    with urllib.request.urlopen(req,timeout=60) as r:
        d=r.read(); return r.status,len(d),round(time.time()-t,2),hashlib.md5(d).hexdigest()
def chunked(u, ua, total, size):
    t=time.time(); out=b''; pos=0; codes=[]
    while pos<total:
        e=min(pos+size-1,total-1)
        req=urllib.request.Request(u,headers={'User-Agent':ua,'Range':f'bytes={pos}-{e}'})
        with urllib.request.urlopen(req,timeout=60) as r: out+=r.read(); codes.append(r.status)
        pos=e+1
    return set(codes),len(out),round(time.time()-t,2),hashlib.md5(out).hexdigest()
for itag in (140, 251):
    f = next((x for x in fm if x['itag']==itag), None)
    if not f: continue
    tot=int(f['contentLength']); u=f['url']; ua=ctx['userAgent']
    print('itag',itag,'total',tot)
    print('  single GET   ',full(u,ua))
    print('  1MB chunks   ',chunked(u,ua,tot,1<<20))
    print('  10MB chunks  ',chunked(u,ua,tot,10<<20))
