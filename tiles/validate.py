import json,struct,sys
from pathlib import Path
base=Path(sys.argv[1]); m=json.loads((base/'metadata.json').read_text())
assert m['format']=='URT1' and m['minZoom']==0 and m['maxZoom']==19
count=refs=frames=total=0
for z in range(20):
    opts=set()
    assert m['coverage'][str(z)]
    for k in m['coverage'][str(z)]:
        p=base/('z'+str(z))/(k+'.bin')
        with p.open('rb') as f:
            magic,nr,nf=struct.unpack('>III',f.read(12)); assert magic==0x55525431 and nr and nf
            forest_frames=set()
            for t,o,i in struct.iter_unpack('>III',f.read(12*nr)):
                assert t<16 and i<nf and o<65536
                opts.add(o)
                if 20000<=o<20030: forest_frames.add(i)
            for i in range(nf):
                l=struct.unpack('>I',f.read(4))[0]
                assert l>=32
                head=f.read(24)
                assert head[:8]==b'\x89PNG\r\n\x1a\n'
                w,h=struct.unpack('>II',head[16:24]); assert w==h and w in [64,256]
                if i in forest_frames: assert w==256, ('low-resolution forest',z,k,i,w)
                f.seek(l-24,1)
            assert f.tell()==p.stat().st_size
        count+=1;refs+=nr;frames+=nf;total+=p.stat().st_size
    assert set(range(30)).issubset(opts),('missing tree options',z)
    assert set(range(20000,20030)).issubset(opts),('missing forest options',z)
    assert set(range(20100,20130)).issubset(opts),('missing entry options',z)
    for mi,mode in enumerate(['old','none'],1):
        base_cells={(a[0],a[1]):a[2:12] for a in m['modes']['now']['cells']}
        test_cells={(a[0],a[1]):a[2:12] for a in m['modes'][mode]['cells']}
        for k in range(10):
            if any(abs(base_cells.get(c,[0]*10)[k]-test_cells.get(c,[0]*10)[k])>=.01 for c in base_cells.keys()|test_cells.keys()):
                assert 20200+mi*10+k in opts,('missing delta option',z,mode,k)
    for mi,mode in enumerate(['now','old','none']):
        for i,a in enumerate(m['modes'][mode]['entries']):
            for k in range(10):
                if a[k+2]>0:
                    assert 20300+i*30+mi*10+k in opts,('missing selected entry',z,mode,i,k)
    for mi,mode in enumerate(['now','old','none']):
        fs=m['calculation']['scenarios'][mode].get('forestFlow')
        if fs:
            for k in range(10):
                if fs['visibleMask'] & (1<<k): assert 40500+mi*10+k in opts, ('missing aggregate forest flow',z,mode,k)
                for i,mask in enumerate(fs['entryMasks']):
                    if mask & (1<<k): assert 40600+i*30+mi*10+k in opts, ('missing selected forest flow',z,mode,i,k)
    print('validated z',z,len(m['coverage'][str(z)]),'packs',len(opts),'options',flush=True)
assert (count,refs,frames,total)==(m['packCount'],m['optionRefs'],m['pngCount'],m['packBytes'])
print('Validated',count,'packs',frames,'PNGs',refs,'references',total,'bytes')
