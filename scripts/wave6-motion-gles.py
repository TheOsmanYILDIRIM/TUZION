#!/usr/bin/env python3
"""Independent Mesa GLES3 pbuffer verification; run from repo root.
Requires NumPy, Pillow, SciPy and Mesa EGL; no Android or hardware FPS claim.
"""
import ctypes as C
import os
import argparse
import subprocess
from pathlib import Path
import numpy as np
from scipy.ndimage import distance_transform_cdt
from PIL import Image, ImageDraw, ImageFont
os.environ.setdefault('EGL_PLATFORM','surfaceless')
os.environ.setdefault('LIBGL_ALWAYS_SOFTWARE','1')
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument("--assets",type=Path,default=Path("app/src/main/assets/tuzion_graphics"))
parser.add_argument("--old",type=Path,help="optional baseline photo.frag file; otherwise git show pinned baseline")
parser.add_argument("--output",type=Path,default=Path("motion-verification.png"))
args=parser.parse_args()
W,H=480,640
I,P,F=C.c_int,C.c_void_p,C.c_float
E=C.CDLL('libEGL.so.1')
def bind(lib,name,rest,args):
    f=getattr(lib,name);f.restype=rest;f.argtypes=args;return f
def eg(name,rest,*args):return bind(E,name,rest,list(args))
display=eg('eglGetDisplay',P,P)(None)
a,b=I(),I();assert eg('eglInitialize',I,P,P,P)(display,C.byref(a),C.byref(b))
assert eg('eglBindAPI',I,I)(0x30A0)
attrs=(I*15)(0x3033,1,0x3040,0x40,0x3024,8,0x3023,8,0x3022,8,0x3021,8,0x3038,0,0)
config=P();count=I();assert eg('eglChooseConfig',I,P,P,P,I,P)(display,attrs,C.byref(config),1,C.byref(count)) and count.value
surface=eg('eglCreatePbufferSurface',P,P,P,P)(display,config,(I*5)(0x3057,W,0x3056,H,0x3038))
context=eg('eglCreateContext',P,P,P,P,P)(display,config,None,(I*3)(0x3098,3,0x3038))
assert surface and context and eg('eglMakeCurrent',I,P,P,P,P)(display,surface,surface,context)
proc=eg('eglGetProcAddress',P,C.c_char_p)
def gl(name,rest,*args):
    addr=proc(name.encode());assert addr,name
    return C.CFUNCTYPE(rest,*args)(addr)
G={}
for name,rest,types in [
('GetString',C.c_char_p,[I]),('GetError',I,[]),('CreateShader',I,[I]),('ShaderSource',None,[I,I,P,P]),('CompileShader',None,[I]),('GetShaderiv',None,[I,I,P]),('GetShaderInfoLog',None,[I,I,P,P]),('CreateProgram',I,[]),('AttachShader',None,[I,I]),('LinkProgram',None,[I]),('GetProgramiv',None,[I,I,P]),('GetProgramInfoLog',None,[I,I,P,P]),('UseProgram',None,[I]),('GetUniformLocation',I,[I,C.c_char_p]),('Uniform1i',None,[I,I]),('Uniform1f',None,[I,F]),('Uniform2f',None,[I,F,F]),('Uniform4f',None,[I,F,F,F,F]),('GenTextures',None,[I,P]),('ActiveTexture',None,[I]),('BindTexture',None,[I,I]),('TexParameteri',None,[I,I,I]),('TexImage2D',None,[I,I,I,I,I,I,I,I,P]),('GenVertexArrays',None,[I,P]),('BindVertexArray',None,[I]),('Viewport',None,[I,I,I,I]),('Disable',None,[I]),('ClearColor',None,[F,F,F,F]),('Clear',None,[I]),('DrawArrays',None,[I,I,I]),('ReadPixels',None,[I,I,I,I,I,I,P])]:G[name]=gl('gl'+name,rest,*types)
print('GLES',G['GetString'](0x1F02).decode(),G['GetString'](0x1F01).decode(),flush=True)
def compile_shader(src,kind):
    s=G['CreateShader'](kind);data=C.c_char_p(src.encode());G['ShaderSource'](s,1,C.byref(data),None);G['CompileShader'](s);ok=I();G['GetShaderiv'](s,0x8B81,C.byref(ok))
    if not ok.value:
        msg=C.create_string_buffer(16384);G['GetShaderInfoLog'](s,len(msg),None,msg);raise RuntimeError(msg.value.decode())
    return s
def program(frag):
    p=G['CreateProgram']();G['AttachShader'](p,compile_shader((args.assets/'photo.vert').read_text(),0x8B31));G['AttachShader'](p,compile_shader(frag,0x8B30));G['LinkProgram'](p);ok=I();G['GetProgramiv'](p,0x8B82,C.byref(ok))
    if not ok.value:
        msg=C.create_string_buffer(16384);G['GetProgramInfoLog'](p,len(msg),None,msg);raise RuntimeError(msg.value.decode())
    return p
baseline=args.old.read_text() if args.old else subprocess.check_output(['git','show','01023b13530e8ece980af2e21714c838a41a56ba:app/src/main/assets/tuzion_graphics/photo.frag'],text=True)
shader=(args.assets/'photo.frag').read_text()
old=program(baseline);new=program(shader)
# Instrument only the output encoding, preserving all actual shader sampling logic.
diagnostic=program(shader.replace('fragColor = vec4(rgb, 1.0);', 'if (any(isnan(uv)) || any(isinf(uv)) || any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0)))) { fragColor = vec4(0.0); } else { vec2 q = floor(uv * 65535.0 + 0.5); fragColor = vec4(floor(q.x / 256.0), mod(q.x,256.0), floor(q.y / 256.0), mod(q.y,256.0)) / 255.0; }'))
vao=I();G['GenVertexArrays'](1,C.byref(vao));G['BindVertexArray'](vao.value);G['Viewport'](0,0,W,H);G['Disable'](0x0BD0)
Y,X=np.mgrid[:H,:W];u=(X+.5)/W;v=(Y+.5)/H
# Textured torso, hinged ribbon and water: all original procedural fixtures.
rng=np.random.default_rng(55);noise=rng.normal(0,2,(H,W));rgb=np.stack([29+24*v+noise,38+22*v+noise,54+30*v+noise],-1)
torso=((u-.5)/.29)**2+((v-.48)/.36)**2<1
weave=10*np.sin(X*.66)+5*np.sin(Y*.9)+12*np.cos(Y*.22)
for i,base in enumerate((142,105,72)):rgb[...,i]=np.where(torso,base+weave+30*(1-np.abs(u-.5)*2)+noise,rgb[...,i])
# Clear registration markers across textile and border.
for px,py in [(240,300),(240,220),(240,380),(176,300),(304,300)]:
    dot=(X-px)**2+(Y-py)**2<=5**2;rgb[dot]=[238,224,173]
body=np.clip(rgb,0,255).astype(np.uint8)
ribbon=(abs(u-(.5+.035*np.sin(v*11)))<.105)&(v>.12)&(v<.86)
rgb=np.stack([27+16*v+noise,48+22*v+noise,50+32*v+noise],-1)
stripe=22*np.sin(Y*.22)+12*np.sin(X*.35)
for i,base in enumerate((175,101,57)):rgb[...,i]=np.where(ribbon,base+stripe+noise,rgb[...,i])
for px,py in [(240,140),(240,240),(240,340),(240,440)]:rgb[(X-px)**2+(Y-py)**2<=5**2]=[248,223,162]
pendulum=np.clip(rgb,0,255).astype(np.uint8)
waterfield=17*np.sin(Y*.22+4*np.sin(X*.055))+13*np.sin(X*.14+Y*.09)+9*np.cos(Y*.47-X*.11)+noise
water=np.clip(np.stack([26+waterfield*.55,110+waterfield,147+waterfield],-1),0,255).astype(np.uint8)
maskbody=(((u-.5)/.42)**2+((v-.48)/.43)**2<1)&(((u-.38)**2+(v-.32)**2)>.018**2)
maskpivot=(u>.17)&(u<.83)&(v>.09)&(v<.95)&(((u-.5)**2+(v-.18)**2)>.022**2)
maskwater=(((u-.5)/.43)**2+((v-.5)/.42)**2<1)&(((u-.68)**2+(v-.36)**2)>.035**2)
blank=np.zeros((H,W),bool)
def packed(mask):
    # Same Chebyshev metric, image-edge distance, 1.5px margin and floor as Kotlin.
    dist=distance_transform_cdt(np.pad(mask,1),metric='chessboard')[1:-1,1:-1]
    green=np.clip(((np.maximum(dist-1.5,0)/max(W,H)/.064)*255).astype(np.int32),0,255).astype(np.uint8)
    return np.stack([mask.astype(np.uint8)*255,green,np.zeros_like(green),np.full_like(green,255)],-1)
def texture(arr,unit):
    arr=np.ascontiguousarray(arr);tex=I();G['GenTextures'](1,C.byref(tex));G['ActiveTexture'](0x84C0+unit);G['BindTexture'](0x0DE1,tex.value)
    for param,val in [(0x2801,0x2601),(0x2800,0x2601),(0x2802,0x812F),(0x2803,0x812F)]:G['TexParameteri'](0x0DE1,param,val)
    G['TexImage2D'](0x0DE1,0,0x8058,W,H,0,0x1908,0x1401,arr.ctypes.data);return tex.value
photos=[texture(np.dstack([p,np.full((H,W),255,np.uint8)]),0) for p in (body,pendulum,water)]
masks=[texture(packed(m),1) for m in (maskbody,maskpivot,maskwater,blank)]
def render(p,photo,stack=(),pair=None,placement=(0,0,1,1),crop=(0,0,1,1),rgba=False):
    G['UseProgram'](p)
    def uniform(name,*vals):
        loc=G['GetUniformLocation'](p,name.encode())
        if loc<0:return
        if len(vals)==1:G['Uniform1i' if isinstance(vals[0],int) else 'Uniform1f'](loc,*vals)
        else:G['Uniform'+str(len(vals))+'f'](loc,*vals)
    def slot(unit,name,tex):G['ActiveTexture'](0x84C0+unit);G['BindTexture'](0x0DE1,tex);uniform(name,unit)
    def params(prefix,index,entry):
        mask,kind,amp,phase,pivot,freq,ratio=entry
        tail='' if index is None else f'[{index}]'
        uniform(prefix+'Wind'+tail,1.,.2,amp,phase);uniform(prefix+'Kind'+tail,kind);uniform(prefix+'Shape'+tail,*pivot,freq,ratio)
    slot(0,'uPhoto',photo);slot(1,'uRegionalMask',pair[0] if pair else masks[3]);uniform('uRegionalWind',0.,0.,0.,0.);uniform('uRegionalKind',0)
    if pair:params('uRegional',None,pair)
    uniform('uSourceScale',1.,H/W);uniform('uCrop',*crop);uniform('uPlacement',*placement)
    x,y,w,h=placement;xx=max(x,0);yy=max(y,0);uniform('uVisibleQuad',xx,yy,min(x+w,1)-xx,min(y+h,1)-yy)
    uniform('uExposure',0.);uniform('uSaturation',1.);uniform('uVignette',0.);uniform('uGrade',1.,0.,0.,0.)
    uniform('uLayerCount',len(stack))
    for i in range(8):
        slot(2+i,'uLayerMask'+str(i),stack[i][0] if i<len(stack) else masks[3]);
        if i<len(stack):params('uLayer',i,stack[i])
    G['ClearColor'](22/255,40/255,58/255,1);G['Clear'](0x4000);G['DrawArrays'](5,0,4)
    out=np.empty((H,W,4),np.uint8);G['ReadPixels'](0,0,W,H,0x1908,0x1401,out.ctypes.data);assert G['GetError']()==0
    return out[::-1,:,:4 if rgba else 3].copy()
def entry(i,kind,phase,amp=.02,pivot=(.5,.48),freq=4.,ratio=.65):return (masks[i],kind,amp,phase,pivot,freq,ratio)
def diff(a,b):return np.any(a!=b,axis=-1)
def delta(a,b):return np.abs(a.astype(np.int16)-b.astype(np.int16))
rows=[]
for i,kind,label,pivot,mask in [(0,1,'BREATH: textured torso',(.5,.48),maskbody),(1,2,'SWAY: hinged ribbon',(.5,.18),maskpivot),(2,3,'RIPPLE: radial water',(.5,.5),maskwater)]:
    base=render(new,photos[i]);frames=[]
    for phase in (0.,.25,.5,.75,1.):
        e=entry(i,kind,phase,pivot=pivot);f=render(new,photos[i],[e]);frames.append(f)
        assert not diff(base,f)[~mask].any(),(label,phase,'exterior or pin')
        assert np.array_equal(f,render(new,photos[i],pair=e)),(label,phase,'pair parity')
        assert np.array_equal(base,render(new,photos[i],[entry(i,kind,phase,0.,pivot)]))
        assert np.array_equal(base,render(new,photos[i],[entry(3,kind,phase,pivot=pivot)]))
    assert delta(frames[0],frames[-1]).max()<=1
    changed=int(diff(frames[1],frames[3]).sum());assert changed>1000
    print(label,'changed pixels quarter vs three-quarter',changed,'loop max channel difference',delta(frames[0],frames[-1]).max(),'exterior/pins 0',flush=True)
    rows.append((label,base,frames[1],frames[3],np.clip(delta(frames[1],frames[3])*5,0,255).astype(np.uint8)))
# Wind default old exact parity in pair and stack, all phase values and placement.
for phase in (0.,.17,.25,.5,.75,.99):
    e=entry(0,0,phase)
    for place in ((0,0,1,1),(-.5,-.5,2,2),(-1.5,-1.5,4,4)):
        for kwargs in (dict(stack=[e]),dict(pair=e)):
            assert np.array_equal(render(old,photos[0],placement=place,**kwargs),render(new,photos[0],placement=place,**kwargs)),('wind parity',phase,place)
print('WIND exact parity: 36 old/new comparisons',flush=True)
# Combined ordered layers and 2x/4x placement: compare same placement with identity.
stack=[entry(0,1,.25),entry(1,2,.75,pivot=(.5,.18)),entry(2,3,.25,pivot=(.5,.5))]
for z in (1,2,4):
    place=((1-z)/2,(1-z)/2,z,z);base=render(new,photos[0],placement=place);f=render(new,photos[0],stack,placement=place)
    assert diff(base,f).sum()>1000
    source_u=(u-place[0])/z;source_v=(v-place[1])/z
    # Conservative 2-pixel margin away from texture interpolation support.
    xi=np.clip((source_u*W).astype(int),0,W-1);yi=np.clip((source_v*H).astype(int),0,H-1)
    outside=distance_transform_cdt(np.pad(~(maskbody|maskpivot|maskwater),1),metric='chessboard')[1:-1,1:-1][yi,xi]>2
    assert not diff(base,f)[outside].any()
    print('combined zoom',z,'changed',diff(base,f).sum(),flush=True)
    if z!=1:rows.append((f'Combined stack / {z}x placement',base,f,render(new,photos[0],list(reversed(stack)),placement=place),np.clip(delta(base,f)*5,0,255).astype(np.uint8)))
# Decode a high-precision UV diagnostic framebuffer. Same kernel/guards, only final
# color output changed; 16-bit quantization is explicit and tested against the identity.
def uv_field(stack):
    f=render(diagnostic,photos[0],stack,rgba=True).astype(np.float64)
    assert np.any(f!=0,axis=-1).all(), "nonfinite/out-of-source UV sentinel"
    return np.stack([(f[...,0]*256+f[...,1])/65535,(f[...,2]*256+f[...,3])/65535],-1)
ref=uv_field([]); tolerance=2*np.sqrt(2)/65535
assert np.max(np.abs(ref-np.stack([u,v],-1)))<2/65535
for kind in (1,2,3):
    highest=0.
    for phase in (0.,.125,.25,.375,.5,.625,.75,.875,1.):
        for freq in ((1.,4.,12.) if kind==3 else (4.,)):
            field=uv_field([entry(0,kind,phase,freq=freq,pivot=(.5,.48))]);d=field-ref
            assert np.isfinite(field).all() and field.min()>=0 and field.max()<=1
            assert np.linalg.norm(d,axis=-1).max()<=.02+tolerance
            assert not np.any(d[~maskbody])
            highest=max(highest,float(np.linalg.norm(d,axis=-1).max()))
    print('kind',kind,'sample UV maximum (16-bit diagnostic)',round(highest,6),flush=True)
# Verify expansion/contraction signs and pivot rotation; radial displacement in pixel units.
d=uv_field([entry(0,1,.25,pivot=(.5,.48))])-ref
assert d[220,240,1]>0 and d[380,240,1]<0 and d[307,176,0]>0 and d[307,304,0]<0
d=uv_field([entry(1,2,.25,pivot=(.5,.18))])-ref;assert d[350,240,0]>0
# High-frequency radial stress, smooth fully painted interior. Check positive Jacobian
# away from mask/pin boundaries; do not imply arbitrary mask geometry is fold-free.
full=texture(packed(np.ones((H,W),bool)),1)
interior=(u>.18)&(u<.82)&(v>.18)&(v<.82)
min_det=100.
for phase in (0.,.125,.25,.375,.5,.625,.75,.875):
    field=uv_field([(full,3,.02,phase,(.5,.5),12.,.65)])
    dx=np.gradient(field,axis=1)*W;dy=np.gradient(field,axis=0)*H
    det=dx[...,0]*dy[...,1]-dx[...,1]*dy[...,0]
    min_det=min(min_det,float(det[interior].min()))
    assert det[interior].min()>0,('radial fold',phase,det[interior].min())
print('12-cycle ripple full interior min sampled Jacobian',round(min_det,4),flush=True)
# All eight slots: repeated independent parameters, order matters. Per-layer bound
# is not a cap on the accumulated eight-layer displacement.
eight=[entry(i%3,1+i%3,.125+i*.09,amp=.008,pivot=(.45,.45)) for i in range(8)]
a=render(new,photos[0],eight);b=render(new,photos[0],list(reversed(eight)))
assert diff(a,b).sum()>1000
assert not diff(a,render(new,photos[0]))[~(maskbody|maskpivot|maskwater)].any()
print('eight-layer order changed',diff(a,b).sum(),flush=True)
# Radial direction and finite exact center at a texel center.
pivot=(float(u[320,240]),float(v[320,240]));field=uv_field([entry(2,3,.25,pivot=pivot)]);d=field-ref
assert np.linalg.norm(d[320,240])<=tolerance
for y,x in ((320,300),(250,240),(365,280)):
    radial=np.array([(u[y,x]-pivot[0])*W,(v[y,x]-pivot[1])*H]);motion=d[y,x]*np.array([W,H])
    assert abs(radial[0]*motion[1]-radial[1]*motion[0])<2.0
# Visual montage: actual framebuffer pixels, not CPU approximation.
try:
    font=ImageFont.truetype('DejaVuSans.ttf',15);small=ImageFont.truetype('DejaVuSans.ttf',13)
except OSError:
    font=small=ImageFont.load_default()
tw,th=240,320;out=Image.new('RGB',(4*(tw+12)+12,len(rows)*(th+43)+52),(20,26,34));draw=ImageDraw.Draw(out)
draw.text((12,9),'TUZION / Wave 6A — actual GLES3 readback; synthetic source fixtures',font=font,fill='white')
for j,title in enumerate(('Identity','Phase 0.25 / forward','Phase 0.75 / reverse order','Difference ×5')):draw.text((12+j*(tw+12),31),title,font=small,fill='white')
for i,row in enumerate(rows):
    yy=55+i*(th+43);draw.text((12,yy),row[0],font=font,fill='white')
    for j,frame in enumerate(row[1:]):out.paste(Image.fromarray(frame).resize((tw,th),Image.Resampling.LANCZOS),(12+j*(tw+12),yy+21))
out.save(args.output);print('PASS',flush=True)
