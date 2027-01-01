#!/usr/bin/env python3
"""Put the live-screen add-on into an FM-1 firmware package.  inject.py IN.fwsc OUT.fwsc SITE_PC_HEX
The package's own layout and checksums are recomputed first and must match, so a package that is not understood is left alone."""
import struct,sys
def _t():
    t=[]
    for i in range(256):
        c=i<<8
        for _ in range(8): c=((c<<1)^0x1021) if c&0x8000 else c<<1
        t.append(c&0xffff)
    return t
T=_t()
import binascii
def crc16(d,c=0): return binascii.crc_hqx(bytes(d),c)
def _ks(key):
    o=bytearray()
    for _ in range(32): o.append(key&255); key=((key<<1)^(0x1021 if key&0x8000 else 0))&0xffff
    return bytes(o)
def enc(d,key=0xffff):
    o=bytearray(d)
    for i in range(len(o)): o[i]^=key&255; key=((key<<1)^(0x1021 if key&0x8000 else 0))&0xffff
    return o
def sfc(d,key,_c={}):   # from the area's start
    n=(len(d)+31)//32
    if (key,n) not in _c: _c.clear(); _c[key,n]=b''.join(_ks((key^(i<<3))&0xffff) for i in range(n))
    k=_c[key,n][:len(d)]; return bytearray((int.from_bytes(d,'little')^int.from_bytes(k,'little')).to_bytes(len(d),'little'))
class No(Exception): pass
u16=lambda b,o:struct.unpack_from('<H',b,o)[0]; u32=lambda b,o:struct.unpack_from('<I',b,o)[0]
def key_of(d):
    s=sum(d[:16])&255; s=0xaa if s>=0xe0 else 0x55 if s<=0x10 else s
    return sum(1<<i for i in range(16) if (d[16+i]^d[15-i])<s)
def name(h): return h[16:32].split(b'\0')[0].decode('latin1')
def parse(f):
    if len(f)<0x3c0+0x400: raise No('too short')
    marks=bytes(f[i*0x30+0x2f] for i in range(20)); log=bytearray(b''.join(f[i*0x30:i*0x30+0x2f] for i in range(20))+f[20*0x30:])
    hdr=enc(log[:0x40])
    if crc16(hdr[2:])!=u16(hdr,0): raise No('header')
    n=u16(hdr,8); ents=[enc(log[0x40+i*0x50:0x40+(i+1)*0x50]) for i in range(n)]
    if crc16(log[0x40:0x40+n*0x50])!=u16(hdr,2): raise No('list')
    fl=[i for i,e in enumerate(ents) if u16(e,2)==0 or name(e[0x30:]+bytes(16))=='flash.bin']
    k=next((i for i,e in enumerate(ents) if e[0x40:0x49]==b'flash.bin'),None)
    if k is None: raise No('no flash.bin')
    off,ln=u32(ents[k],12),u32(ents[k],16)
    return marks,log,hdr,ents,k,off,ln
def offs(e): return u32(e,12),u32(e,16)
import re,subprocess,tempfile,os
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
from lab import R
CL=os.environ.get('JIELI_TOOLCHAIN') or os.path.expanduser('~/.jieli/toolchain')
CL+='/'
def dis(code):   # [(offset, length, text, in an if-block)]
    with tempfile.TemporaryDirectory(dir=R/'tmp') as d:
        open(d+'/x.bin','wb').write(code); open(d+'/a.c','w').write('__asm__(".section .fw,\\"ax\\"\\n.incbin \\"%s/x.bin\\"\\n");\n'%d)
        subprocess.run([CL+'pi32v2/bin/clang','-target','pi32v2','-c',d+'/a.c','-o',d+'/a.o'],check=True)
        t=subprocess.run([CL+'common/bin/objdump','-d','-j','.fw',d+'/a.o'],capture_output=True,text=True,errors='replace').stdout
    L=[]; block=False
    for l in t.splitlines():
        m=re.match(r'\s*([0-9a-f]+):\s+((?:[0-9a-f]{2} )+)\s*\t\s*(.*)',l)
        if m: L.append([int(m[1],16),len(m[2].split()),m[3],block]); block=block or m[3].rstrip().endswith('{')
        elif l.strip().startswith('}'): block='{' in l
    return L
STAY=re.compile(r'goto|call|rts|\bpc\b|\brep\b|\bif|rti|trap|idle|unknown|\{$|sp')
def window(X,at,need,rets=False):
    """Which whole instructions around the one at `at` can move: (start, the one's start, end)."""
    for back in (0x300,0x302,0x200,0x202,0x80,0x82,0x40,0x42):
        lo=max(0,at-back); L=dis(bytes(X[lo:at+0x180]))
        if any(o==at-lo for o,*_ in L): break
    else: raise No('code not understood')
    if rets:                                         # a call may stand here: the function keeps its own rets on the stack
        up=[t for o,n,t,_ in L if o<at-lo and re.search(r'rets|\brts\b|\brti\b|\{pc',t)]
        if not up or not up[-1].startswith('[--sp]'): raise No('no room for the jump')
    to=set()
    for o,n,t,_ in L:
        m=re.search(r'goto (-?\d+) <\.fw\+0x([0-9A-F]+)',t)
        if m: to.add(int(m[2],16))
    U=[]                                             # units: two instructions run together ('#') stay together
    for o,n,t,b in L:
        ok=not b and not STAY.search(t)
        if U and U[-1][3]: U[-1]=[U[-1][0],U[-1][1]+n,U[-1][2] and ok,bool(re.search(r'#(\s|$)',t))]
        else: U.append([o,n,ok,bool(re.search(r'#(\s|$)',t))])
    i=next(k for k,u in enumerate(U) if u[0]<=at-lo<u[0]+u[1])
    for j in range(0,6):
        for k in range(0,6):
            W=U[i-j:i+k+1]; a,z=W[0][0],W[-1][0]+W[-1][1]
            if i-j<0 or z-a<need: continue
            if all(u[2] for u in W) and not any(a<x<z for x in to): return a+lo,U[i][0]+lo,z+lo
    raise No('no room for the jump')
def hooks(info):
    d={}
    for x in info.get('sites',[]):
        if x[1]!='dma': continue
        h=d.setdefault(int(x[0],16),dict(at=x[7],p=0xffff,n=0xffff,lo=1<<30,hi=0,hits=0)); h['p']&=x[8][0]; h['n']&=x[8][1]; h['lo']=min(h['lo'],x[4]); h['hi']=max(h['hi'],x[5]); h['hits']+=x[3]
    if not d: raise No('no transfers')
    low=lambda m:(m&-m).bit_length()-1
    out=[]
    for pc,h in sorted(d.items()):
        if pc>=0x02000000: at=pc-0x02000000
        elif len(h['at'])==1: at=h['at'][0]+8
        else: raise No('RAM code not in the flash as it is')
        if not h['p']: raise No('address in no register')
        pn=low(h['p'])|(low(h['n'])<<4 if h['n'] else 256|h['hi']<<12)
        if not h['n'] and h['lo']!=h['hi']: raise No('length in no register')
        out.append((pc,at,pn))
    return out
def usb(info):
    """Where the firmware has its USB-MIDI packets (tools/addr): what live() gets as rx and tx, and whether it is endpoint 4."""
    u=info['usb']; ep=u['eps'][0]&15
    if ep not in (1,4) or u['eps'][1]&15!=ep: raise No('MIDI on endpoint %s'%u['eps'])
    rx=sorted({a for e,a in u['rx'] if e==ep}); tx=[a for e,a in u['tx'] if e==ep]
    if not rx or not tx: raise No('no USB-MIDI traffic')
    if len(rx)>2 or any(a&3 or not 0x01C00000<=a<0x01C80000 for a in rx+tx): raise No('USB buffers')
    two=(rx[-1]-rx[0])//4
    if two>127: raise No('USB buffers apart')
    return rx[0]|two<<25,tx[-1],ep==4
def main(src,dst,info,stub):
    rx,tx,ep4=usb(info)
    limits=info.get('limits',())
    f=open(src,'rb').read(); marks,log,hdr,ents,k,_,_=parse(f); e=ents[k]
    # (crc at +6, offset +12?) find the fields by what fits
    pos=[(c,o,l) for c in (6,4) for o,l in ((10,14),(8,12),(12,16)) if o+4<=0x40 and u32(e,o)+u32(e,l)<=len(log) and u32(e,l)>0x8000 and crc16(log[u32(e,o):u32(e,o)+u32(e,l)])==u16(e,c)]
    if not pos: raise No('flash.bin checksum')
    if pos[0]!=(4,8,12): raise No('entry layout')
    c_,o_,l_=pos[0]; off,ln=u32(e,o_),u32(e,l_); fl=bytearray(log[off:off+ln])
    key=area=None; o=32
    while o+32<=len(fl):
        h=enc(fl[o:o+32]); nm=name(h)
        if nm=='isd_config.ini': a=u32(h,4); key=key_of(fl[a:a+32])
        if nm=='app_dir_head': area=u32(h,4)
        if u16(h,14): break
        o+=32
    if key is None or area is None: raise No('no key or area')
    X=sfc(fl[area:],key); blk=u32(X,8)
    heads=[]; o=32
    while True:
        heads.append((o,name(X[o:o+32])))
        if u16(X,o+14): break
        o+=32
    ao=next((o for o,n in heads if n=='app.bin'),None)
    if ao is None: raise No('no app.bin')
    a0,an=u32(X,ao+4),u32(X,ao+8)
    if crc16(X[a0:a0+an])!=u16(X,ao+2) or crc16(X[32:blk])!=u16(X,2) or crc16(X[ao+2:ao+32])!=u16(X,ao) or crc16(X[2:32])!=u16(X,0): raise No('app checksums')
    # ---- a boot check of the app's own (CRBM: 1, length, CRC-32 of that much from 0x02001000, CRC-32 of the record)
    import zlib
    boot=[i for i in (m.start() for m in re.finditer(b'CRBM',bytes(X[a0:a0+an]))) for i in (i+a0,) if zlib.crc32(X[i:i+16])==u32(X,i+16)]
    for i in boot:
        if zlib.crc32(X[0x1000:0x1000+u32(X,i+8)])!=u32(X,i+12): raise No('boot check')
    # ---- the places
    H=[]
    for pc,at,pn in hooks(info):
        far=pc<0x02000000 and abs(pc-(0x02000000+a0+an))>0x3F0000
        if not a0<=at<a0+an: raise No('site outside app.bin')
        if not far: H.append((pc-at,0,pn)+window(X,at,4)); continue
        try: H.append((pc-at,1,pn)+window(X,at,12))
        except No: H.append((pc-at,2,pn)+window(X,at,6,True))
    H=[h[:2]+(h[2]|(1024 if ep4 else 0),)+h[3:] for h in H]
    H.sort(key=lambda h:h[3])
    if any(p[5]>q[3] for p,q in zip(H,H[1:])): raise No('places overlap')
    size=((len(stub)+3)&~3)+sum(76+h[5]-h[3] for h in H)
    # ---- room: at the end of app.bin (the free part of a padded one), else after it, what follows moved up
    tail=len(bytes(X[a0:a0+an]).rstrip(b'\xff')); at_stub=(a0+an-size)&~15   # (as far from the firmware's own data as can be: that may end in 0xff too)
    if at_stub<a0+tail+16:
        at_stub=(a0+an+15)&~15; grow=(at_stub-a0-an+size+31)&~31
        cfg=u32(X,blk+8); end=blk+cfg
        if name(X[blk:blk+32]) not in ('cfg','EXT_RESERVED'): raise No('no cfg after the area')
        # (No room, as in JIANT FM: a block more for the application, with its storage (VM) beginning a block later, runs and shows its screen. But the
        # update loaders of 2026 write the flash up to 0x93000 whatever the package's length, so the block never arrives: JIANT's own, and KMEN's
        # with JIANT's image as well. LOOM-8's, built for 0x97000, takes no other package than its own shape.
        # Nor behind the code files JIANT's loader writes beyond the image and JIANT runs where they lie (c2.bin at 0xC8000, bt.bin at 0xEA000, inside
        # the limits it sets for code): the loader takes c2.bin up to 0x8000 and bt.bin up to 0x12000, which leaves 192 and 20 bytes. With the 420
        # that are free at the end of its app.bin: 632 in three places, for a sender of 1076 in one.
        # Tried 2026-12-31. What would do: 1.2 kB left free at the end of app.bin, by whoever builds the firmware; JIANT FM has 420 there.)
        if area+end+grow>len(fl) or any(b!=0xff for b in fl[area+end:area+end+grow]): raise No('no room')
        X[a0+an+grow:end+grow]=X[a0+an:end]; X[a0+an:a0+an+grow]=b'\xff'*grow
        for o,nm in heads:
            if u32(X,o+4)>=a0+an and u32(X,o+4)<blk and X[o+12]==0x82: struct.pack_into('<I',X,o+4,u32(X,o+4)+grow)
        an+=grow; blk+=grow; struct.pack_into('<I',X,ao+8,an); struct.pack_into('<I',X,8,blk)
    def rel(frm,to,op):                              # op 0xc0 goto, 0x80 call; +-4 MB
        d=(to-frm-4)//2
        if not -1<<21<=d<1<<21: raise No('jump too far')
        return struct.pack('<BBH',op|(d>>16&0x3f),0xea,d&0xffff)
    B=0x02000000; X[at_stub:at_stub+len(stub)]=stub; t0=at_stub+((len(stub)+3)&~3)
    for base,far,pn,a,i,z in H:                      # base: where the code runs, less its place in the flash
        t=bytearray(bytes.fromhex('d4e80100') if far==1 else b'')       # {r0} = [sp++]
        t+=X[a:i]                                    # the firmware's own instructions before the transfer's start
        t+=bytes.fromhex('e004d9e8ffff64e0000ec1ff')+struct.pack('<I',pn)   # push psr; push rets, r15-r0; r0 = sp; r1 = pn
        t+=b'\xc2\xff'+struct.pack('<I',rx)+b'\xc3\xff'+struct.pack('<I',tx)   # r2, r3: the USB buffers
        t+=rel(t0+len(t),at_stub,0x80)+bytes.fromhex('d1e8ffffa004')    # call live; pop
        t+=X[i:z]                                    # and the start itself, and what follows
        if far==2:                                   # out of a jump's reach, less room: a far call, back by rts
            t+=bytes.fromhex('8000'); X[a:z]=bytes.fromhex('80ff')+struct.pack('<i',B+t0-(base+a+6))+bytes(z-a-6)
        elif far:                                    # out of a jump's reach: through r0, kept on the stack; back by {pc} = [sp++]
            t+=bytes.fromhex('d8e80300c0ff')+struct.pack('<I',base+z)+bytes.fromhex('8021d4e8010050e90080')
            X[a:a+12]=bytes.fromhex('d8e80100c0ff')+struct.pack('<I',B+t0)+bytes.fromhex('d000')
        else:
            t+=rel(B+t0+len(t),base+z,0xc0); X[a:a+4]=rel(base+a,B+t0,0xc0)
        X[t0:t0+len(t)]=t; t0+=(len(t)+3)&~3
    assert t0<=at_stub+size
    # ---- a firmware that tells the chip where code may run: up to the add-on's end
    end=0x02000000+((at_stub+size+3)&~3)
    done,miss,put=set(),set(),[]
    for pc,reg,v in limits:
        if not 0x02000000<=v<end or int(pc,16)<0x02000000: continue
        c=int(pc,16)-0x02000000; w=struct.pack('<I',v)
        hit=[i for i in range(max(a0,c-200),c) if X[i]>>4==0xc and X[i+1]==0xff and X[i+2:i+6]==w]
        if not hit: miss.add(v); continue
        done.add(v); put.append(hit[-1]+2); struct.pack_into('<I',X,hit[-1]+2,end)
    if miss-done: raise No('code limit')
    was=[u32(X,i+12) for i in boot]
    for i in boot: struct.pack_into('<I',X,i+12,zlib.crc32(X[0x1000:0x1000+u32(X,i+8)])); struct.pack_into('<I',X,i+16,zlib.crc32(X[i:i+16]))
    for o,nm in heads:
        if X[o+12]==0x82:
            a,l=u32(X,o+4),u32(X,o+8); struct.pack_into('<H',X,o+2,crc16(X[a:a+l]))
        struct.pack_into('<H',X,o,crc16(X[o+2:o+32]))
    struct.pack_into('<H',X,2,crc16(X[32:blk])); struct.pack_into('<H',X,0,crc16(X[2:32]))
    # ---- back
    fl[area:]=sfc(X,key)
    for w,i in zip(was,boot):                        # fonts and sounds behind the application that only go with this one: "CRES", at 16 the application's CRC-32, at 60 its header's
        for j in range((area+blk+4095)&~4095,ln-64,4096):
            if fl[j:j+4]==b'CRES' and u32(fl,j+16)==w:
                if zlib.crc32(fl[j:j+60])!=u32(fl,j+60): raise No('pack')
                struct.pack_into('<I',fl,j+16,u32(X,i+12)); struct.pack_into('<I',fl,j+60,zlib.crc32(fl[j:j+60]))
    log[off:off+ln]=fl; struct.pack_into('<H',e,c_,crc16(fl)); ents[k]=e
    struct.pack_into('<H',hdr,2,crc16(b''.join(enc(x) for x in ents))); struct.pack_into('<H',hdr,0,crc16(hdr[2:]))
    log[:0x40]=enc(hdr); 
    for i,x in enumerate(ents): log[0x40+i*0x50:0x40+(i+1)*0x50]=enc(x)
    out=b''.join(bytes(log[i*0x2f:(i+1)*0x2f])+marks[i:i+1] for i in range(20))+bytes(log[20*0x2f:])
    assert len(out)==len(f); open(dst,'wb').write(out)
    # what Crate needs to do the same: only places, no code. at, limits, then per place: from, the start, to, registers, how, (where it runs, if not in the flash)
    sites=';'.join('.'.join(f'{v:x}' for v in (a,i,z,pn,far)+((base,) if base!=B else ())) for base,far,pn,a,i,z in H)
    return at_stub,len(H),f"{at_stub:x} {','.join(f'{x:x}' for x in sorted(set(put))) or '-'} {sites} {rx:x}.{tx:x}"
if __name__=='__main__':
    import json
    stub=(R/'inj/live.bin').read_bytes(); info=json.loads(sys.argv[3])
    try: a,n,rec=main(sys.argv[1],sys.argv[2],info,stub); print(f'ok: add-on at {0x02000000+a:08x}, {n} place(s); {rec}')
    except No as x: print('no:',x); sys.exit(1)
