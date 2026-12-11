#!/usr/bin/env python3
"""Check whether direct URLs survive sequential range requests (Android VR 1.65.10 reportedly 403s the 2nd range)."""
import sys, json, time, urllib.request, urllib.error
sys.path.insert(0, __file__.rsplit('/',1)[0])
from probe_player import CLIENTS, post
def get_audio(name, vid):
    c=CLIENTS[name]; ctx=dict(c['ctx'],hl='en',gl='US')
    body={'context':{'client':ctx},'videoId':vid,'contentCheckOk':True,'racyCheckOk':True}
    h={'Content-Type':'application/json','User-Agent':ctx['userAgent'],'Origin':'https://'+c['host'],'X-YouTube-Client-Name':str(c['cn']),'X-YouTube-Client-Version':ctx['clientVersion']}
    st,j=post(f"https://{c['host']}/youtubei/v1/player?prettyPrint=false",body,h)
    aud=[f for f in j.get('streamingData',{}).get('adaptiveFormats',[]) if f['mimeType'].startswith('audio/') and f.get('url')]
    return ctx['userAgent'], aud, j
def rng(url, ua, a, b):
    req=urllib.request.Request(url,headers={'User-Agent':ua,'Range':f'bytes={a}-{b}'})
    t=time.time()
    try:
        with urllib.request.urlopen(req,timeout=30) as r:
            d=r.read(); return r.status,len(d),round(time.time()-t,2)
    except urllib.error.HTTPError as e: return e.code,0,round(time.time()-t,2)
if __name__=='__main__':
    vid=sys.argv[1]; clients=sys.argv[2:] or ['visionos','android_vr']
    for n in clients:
        ua,aud,j=get_audio(n,vid)
        if not aud: print(n,'no direct audio', j.get('playabilityStatus',{}).get('reason')); continue
        for itag in (140,251):
            f=next((x for x in aud if x['itag']==itag),None)
            if not f: continue
            total=int(f['contentLength']); u=f['url']
            print(n,'itag',itag,'size',total,'url-params:',sorted({p.split('=')[0] for p in u.split('?')[1].split('&')}))
            pos=0; out=[]
            while pos<total and len(out)<6:
                e=min(pos+(1<<20)-1,total-1); out.append((pos,)+rng(u,ua,pos,e)); pos=e+1
            print('  seq 1MB ranges:',out)
            print('  no-range:', end=' ')
            req=urllib.request.Request(u,headers={'User-Agent':ua})
            try:
                with urllib.request.urlopen(req,timeout=30) as r: print(r.status, len(r.read(300000)))
            except urllib.error.HTTPError as e: print(e.code)
            print('  &range=0-1048575 query param:', rng(u+'&range=0-1048575',ua,0,100))
