"""Compare all non-forest PNGs byte-for-byte after an isolated forest upgrade."""
import json,struct,sys,hashlib
from pathlib import Path
old,new=map(Path,sys.argv[1:3])
a=json.loads((old/'metadata.json').read_text()); b=json.loads((new/'metadata.json').read_text())
assert a['calculation']==b['calculation'] and a['modes']==b['modes']
def tiles(path):
    if not path.exists(): return {}
    with path.open('rb') as f:
        magic,nr,nf=struct.unpack('>III',f.read(12)); assert magic==0x55525431
        refs=list(struct.iter_unpack('>III',f.read(12*nr)))
        wanted={i for t,o,i in refs if not 20000<=o<20030}
        hashes={}
        for i in range(nf):
            n=struct.unpack('>I',f.read(4))[0]
            if i in wanted: hashes[i]=hashlib.sha256(f.read(n)).digest()
            else: f.seek(n,1)
        return {(t,o):hashes[i] for t,o,i in refs if not 20000<=o<20030}
count=0
for z in range(20):
    for k in set(a['coverage'][str(z)]) | set(b['coverage'][str(z)]):
        rel=Path('z'+str(z))/(k+'.bin')
        x=tiles(old/rel); y=tiles(new/rel); assert x==y, ('non-forest tiles changed',z,k)
        count+=len(x)
    print('Non-forest PNGs identical, z',z,flush=True)
assert count>0
print('Verified byte-identical non-forest references:',count)
