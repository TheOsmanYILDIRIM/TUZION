#!/usr/bin/env python3
"""Isolated real GLES3 pbuffer regression. Linux Mesa EGL, Python numpy/Pillow.
Run: python scripts/particle-gles-smoke.py --assets app/src/main/assets/tuzion_graphics --baseline /path/to/baseline --out /tmp/particles
Baseline directory must contain baseline.vert and baseline.frag from pinned shared HEAD.
No Android runtime or phone-performance claim. No app dependencies.
"""
import argparse, ctypes as C, os, json, pathlib, hashlib
import numpy as np
from PIL import Image, ImageDraw
os.environ.setdefault('EGL_PLATFORM','surfaceless')
os.environ.setdefault('LIBGL_ALWAYS_SOFTWARE','1')
P=C.c_void_p; I=C.c_int; U=C.c_uint; F=C.c_float; S=C.c_char_p; B=C.c_ubyte
E=C.CDLL('libEGL.so.1')
def bind(lib,name,ret,*args):
    f=getattr(lib,name); f.restype=ret; f.argtypes=args; return f
getproc=bind(E,'eglGetProcAddress',P,S)
def gl(name,ret,*args):
    p=getproc(name.encode()); assert p,name
    return C.CFUNCTYPE(ret,*args)(p)
def egl(name,ret,*args): return bind(E,name,ret,*args)
W,H=512,384

def init():
    d=egl('eglGetDisplay',P,P)(None); assert d
    a,b=I(),I(); assert egl('eglInitialize',U,P,C.POINTER(I),C.POINTER(I))(d,C.byref(a),C.byref(b))
    assert egl('eglBindAPI',U,U)(0x30A0)
    attrs=(I*15)(0x3033,1,0x3040,0x40,0x3024,8,0x3023,8,0x3022,8,0x3021,8,0x3038,0,0)
    cfg=P(); n=I(); assert egl('eglChooseConfig',U,P,C.POINTER(I),C.POINTER(P),I,C.POINTER(I))(d,attrs,C.byref(cfg),1,C.byref(n)) and n.value
    surf=egl('eglCreatePbufferSurface',P,P,P,C.POINTER(I))(d,cfg,(I*5)(0x3057,W,0x3056,H,0x3038)); assert surf
    ctx=egl('eglCreateContext',P,P,P,P,C.POINTER(I))(d,cfg,None,(I*3)(0x3098,3,0x3038)); assert ctx
    assert egl('eglMakeCurrent',U,P,P,P,P)(d,surf,surf,ctx)
    return d,surf,ctx

def hash_blob(p):
    b=p.read_bytes(); return hashlib.sha1(b'blob '+str(len(b)).encode()+b'\0'+b).hexdigest()
def shader(typ,src):
    s=gl('glCreateShader',U,U)(typ); st=S(src.encode()); gl('glShaderSource',None,U,I,C.POINTER(S),C.POINTER(I))(s,1,C.byref(st),None)
    gl('glCompileShader',None,U)(s); ok=I(); gl('glGetShaderiv',None,U,U,C.POINTER(I))(s,0x8B81,C.byref(ok)); buf=C.create_string_buffer(8192); gl('glGetShaderInfoLog',None,U,I,C.POINTER(I),P)(s,len(buf),None,buf); assert ok.value,buf.value.decode(); return s

def program(v,f):
    p=gl('glCreateProgram',U)();
    for t,s in [(0x8B31,v),(0x8B30,f)]: gl('glAttachShader',None,U,U)(p,shader(t,s))
    gl('glLinkProgram',None,U)(p); ok=I(); gl('glGetProgramiv',None,U,U,C.POINTER(I))(p,0x8B82,C.byref(ok)); buf=C.create_string_buffer(8192); gl('glGetProgramInfoLog',None,U,I,C.POINTER(I),P)(p,len(buf),None,buf); assert ok.value,buf.value.decode(); return p

def uniform(p,name,vals,integer=False):
    loc=gl('glGetUniformLocation',I,U,S)(p,name.encode()); assert loc>=0,name
    if integer: gl('glUniform1i',None,I,I)(loc,int(vals[0]))
    else: gl('glUniform%df'%len(vals),None,I,*([F]*len(vals)))(loc,*vals)

CORNERS=[(-1,-1),(1,-1),(-1,1),(-1,1),(1,-1),(1,1)]
def geometry(n=80, seed=17, box=(.18,.30,.82,.74), fixed=None):
    rng=np.random.default_rng(seed); v=[]
    for i in range(n):
        x,y=rng.uniform(box[:2],box[2:]); p,s,spd,size=rng.random(4)
        if fixed is not None: x,y,p,s,spd,size=fixed
        for q in CORNERS: v.append((x,y,p,s,spd,size,*q))
    return np.array(v,dtype=np.float32).reshape(-1,8)

def clear():
    gl('glViewport',None,I,I,I,I)(0,0,W,H); gl('glClearColor',None,F,F,F,F)(0,0,0,0); gl('glClear',None,U)(0x4000)

def draw(p,v,phase,kind=0,tuning=(.7,.08,0,1),motion=(.1,-1,.025,3),radius=12,color=(1,.85,.55,.85),crop=(0,0,1,1),placement=(0,0,1,1),new=True):
    gl('glUseProgram',None,U)(p)
    for k,val in [('uPhase',(phase,)),('uCrop',crop),('uViewport',(W,H)),('uPlacement',placement),('uMotion',motion),('uRadius',(radius,)),('uColor',color)]: uniform(p,k,val)
    if new and tuning is not None: uniform(p,'uParticleKind',(kind,),True); uniform(p,'uParticleTuning',tuning)
    gl('glBindBuffer',None,U,U)(0x8892,vbo.value); gl('glBufferData',None,U,C.c_ssize_t,P,U)(0x8892,v.nbytes,v.ctypes.data,0x88E4)
    gl('glDrawArrays',None,U,I,I)(4,0,len(v))

def read():
    a=np.empty((H,W,4),dtype=np.uint8); gl('glReadPixels',None,I,I,I,I,U,U,P)(0,0,W,H,0x1908,0x1401,a.ctypes.data); assert gl('glGetError',U)()==0; return a[::-1].copy()

def render(*args,**kw): clear(); draw(*args,**kw); return read()
def diff(a,b): return int(np.any(a!=b,axis=-1).sum())
def center(a):
    y,x=np.indices(a.shape[:2]); w=a[:,:,3].astype(float); return np.array([(x*w).sum(),(y*w).sum()])/w.sum()
def panel(a):
    # Display actual premultiplied render over dark blue (not another shader).
    rgb=a[:,:,:3].astype(float)+(1-a[:,:,3:4]/255)*np.array([10,20,33]); return Image.fromarray(rgb.clip(0,255).astype('uint8'))
def montage(rows,out):
    im=Image.new('RGB',(W*len(rows[0]),(H+28)*len(rows)),(7,12,21)); d=ImageDraw.Draw(im)
    for y,row in enumerate(rows):
        for x,(label,a) in enumerate(row):
            im.paste(panel(a),(x*W,y*(H+28)+28)); d.text((x*W+8,y*(H+28)+7),label,fill='white')
    im.save(out)

if __name__=='__main__':
    ap=argparse.ArgumentParser(); ap.add_argument('--assets',type=pathlib.Path,required=True); ap.add_argument('--baseline',type=pathlib.Path,required=True); ap.add_argument('--out',type=pathlib.Path,required=True); args=ap.parse_args(); args.out.mkdir(parents=True,exist_ok=True)
    base=[args.baseline/('baseline.'+ext) for ext in ['vert','frag']]; new=[args.assets/('regional_dust.'+ext) for ext in ['vert','frag']]
    assert [hash_blob(p) for p in base]==['2511e499a7bb8e3c2db5e8c9118aeb4431fabc29','a580ec2cb17b7ba23e003434db31cf75d7b10336']
    ctx=init(); print(gl('glGetString',S,U)(0x1F02),gl('glGetString',S,U)(0x1F01))
    old=program(*(p.read_text() for p in base)); p=program(*(q.read_text() for q in new)); fallback=program(*(q.read_text() for q in new))
    vao,vbo=U(),U(); gl('glGenVertexArrays',None,I,C.POINTER(U))(1,C.byref(vao)); gl('glBindVertexArray',None,U)(vao.value); gl('glGenBuffers',None,I,C.POINTER(U))(1,C.byref(vbo)); gl('glBindBuffer',None,U,U)(0x8892,vbo.value)
    for i in range(2): gl('glEnableVertexAttribArray',None,U)(i); gl('glVertexAttribPointer',None,U,I,U,B,I,P)(i,4,0x1406,0,32,P(16*i))
    gl('glEnable',None,U)(0x0BE2); gl('glBlendFunc',None,U,U)(1,0x0303)
    v=geometry(); phases=[0,.25,.5]; settings=[((.7,.08,0,1),(.1,-1,.025,3),(1,.83,.56,.85)),((1.1,.3,.004,1),(.6,-.4,.018,5),(1,.86,.24,.9)),((.8,.6,0,1),(.2,-.4,.016,5),(.85,1,.28,.95)),((.12,.02,.025,7),(.2,1,.09,2),(.55,.8,1,.88)),((1.1,.6,.008,1),(.15,1,.026,5),(.9,.97,1,.9))]; names=['DUST','POLLEN','FIREFLY','RAIN','SNOW']; rows=[]; metrics={'hashes':[hash_blob(q) for q in new],'parity':[],'phase_changes':{}}
    for phase in phases:
        a=render(old,v,phase,new=False); b=render(fallback,v,phase,tuning=None); c=render(p,v,phase); metrics['parity'].append([diff(a,b),diff(a,c),int(np.abs(a.astype(int)-c.astype(int)).max())]); assert np.max(np.abs(a.astype(int)-b.astype(int)))<=1 and np.max(np.abs(a.astype(int)-c.astype(int)))<=1
    for k,(t,m,col) in enumerate(settings):
        frames=[render(p,v,phase,k,t,m,color=col) for phase in phases]; assert all(f[:,:,3].max()>0 for f in frames); assert all(np.all(f[:,:,:3]<=f[:,:,3:4]) for f in frames); metrics['phase_changes'][names[k]]=[diff(frames[0],f) for f in frames[1:]]; assert all(metrics['phase_changes'][names[k]])
        rows.append([(f'{names[k]} phase {phase:.2f}',f) for phase,f in zip(phases,frames)])
    montage(rows,args.out/'particle_phases.png')
    # Same origin fixture, no travel, crop/zoom expected centroid, no opacity/count,
    # exact reset and modulo phase, isolated rain alignment and alpha bounds.
    single=geometry(1,fixed=(.5,.5,0,.5,.5,.8)); checks=[]
    for k,(t,m,col) in enumerate(settings):
        static=(t[0],t[1],0,t[3]); a=render(p,single,.5,k,static,(0,0,0,3),color=col); b=render(p,single,.5,k,static,(0,0,0,3),color=col,crop=(.1,.1,.8,.8),placement=(-.5,-.5,2,2)); c=render(p,single,.5,k,static,(0,0,0,3),color=col,placement=(-1.5,-1.5,4,4)); checks.append([(names[k]+' fit',a),(names[k]+' crop / 2x',b),(names[k]+' 4x',c)])
        origin=np.array([(W-1)/2,(H-1)/2]); assert np.linalg.norm(center(a)-origin-(center(b)-origin)/2)<1.0; assert np.linalg.norm(center(a)-origin-(center(c)-origin)/4)<1.0
        assert not render(p,single,0,k,t,m,color=col).any(); assert not render(p,single,.5,k,t,m,color=(*col[:3],0)).any(); assert not render(p,geometry(0),.5,k,t,m,color=col).any()
        wrap_a=render(p,v,0,k,t,m,color=col); wrap_b=render(p,v,1,k,t,m,color=col); print(names[k], "wrap",diff(wrap_a,wrap_b),np.abs(wrap_a.astype(int)-wrap_b.astype(int)).max()); assert np.max(np.abs(wrap_a.astype(int)-wrap_b.astype(int)))<=1; assert not render(p,single,1-1e-5,k,t,m,color=col).any()
    montage(checks,args.out/'particle_shapes_zoom.png')
    # Rain main axis follows direction, including non-square source/crop scaling.
    rain=render(p,single,.5,3,(0,0,0,8),(.5,1,.01,3),color=(1,1,1,1),crop=(.1,0,.8,1)); xy=np.stack(np.where(rain[:,:,3]>12)[::-1],axis=1); _,_,vh=np.linalg.svd(xy-xy.mean(0),full_matrices=False); expected=np.array([.5*W/.8,H]); align=abs(vh[0]@expected/np.linalg.norm(expected)); metrics['rain_alignment']=float(align); assert align>.96
    # Independent emitters composited sequentially; verify both on transparent background.
    clear(); draw(p,geometry(80,box=(.10,.25,.43,.65)),.35,2,*settings[2][:2],color=settings[2][2]); left=read(); draw(p,geometry(80,seed=52,box=(.60,.25,.90,.65)),.35,4,*settings[4][:2],color=settings[4][2]); combined=read(); assert diff(left,combined)>0 and left[:,:W//2,3].sum()>0 and combined[:,W//2:,3].sum()>0
    montage([[('Fireflies + snow, distinct emitter regions',combined),('Rain velocity alignment',rain)]],args.out/'particle_combined.png')
    print(json.dumps(metrics,indent=2)); (args.out/'metrics.json').write_text(json.dumps(metrics,indent=2)+'\n')
