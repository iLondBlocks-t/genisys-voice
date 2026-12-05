import ctypes as C, os, sys, numpy as np
from PIL import Image
sys.argv_=sys.argv
import comp
from comp import G, E
W,H=640,360
# framebuffer
fbo=C.c_uint();rb=C.c_uint();G.glGenFramebuffers(1,C.byref(fbo));G.glBindFramebuffer(0x8D40,fbo)
tex_c=C.c_uint();G.glGenTextures(1,C.byref(tex_c));G.glBindTexture(0xDE1,tex_c)
G.glTexImage2D(0xDE1,0,0x1908,W,H,0,0x1908,0x1401,None);G.glTexParameteri(0xDE1,0x2801,0x2600);G.glTexParameteri(0xDE1,0x2800,0x2600)
G.glFramebufferTexture2D(0x8D40,0x8CE0,0xDE1,tex_c,0)
def mktex(arr,unit,filt=0x2600):
    t=C.c_uint();G.glGenTextures(1,C.byref(t));G.glActiveTexture(0x84C0+unit);G.glBindTexture(0xDE1,t)
    h,w,_=arr.shape;G.glTexImage2D(0xDE1,0,0x1908,w,h,0,0x1908,0x1401,arr.tobytes())
    for p in(0x2801,0x2800):G.glTexParameteri(0xDE1,p,filt)
    G.glTexParameteri(0xDE1,0x2802,0x812F);G.glTexParameteri(0xDE1,0x2803,0x812F);return t
atlas=Image.open('/tmp/apkx/assets/images/terrain-atlas.tga').convert('RGBA'); A=np.array(atlas)
mktex(A,0)
# lightmap: x=block light, y=sky light  (16x16) simple vanilla-like curve
lm=np.zeros((16,16,4),np.uint8)
for y in range(16):
  for x in range(16):
    s=(y/15.0)**1.6*0.95+0.05; b=(x/15.0)**1.6
    v=max(s,b); lm[y,x]=[int(255*min(1,v)),int(255*min(1,v)),int(255*min(1,v)),255]
mktex(lm,1,0x2601)
VS='''#version 300 es
precision highp float;
in vec3 P; in vec4 COLOR_; in vec2 T0; in vec2 T1;
out vec2 uv0; out vec2 uv1; out vec4 color; out vec4 fogColor;
uniform vec2 ofs;
void main(){gl_Position=vec4(P.xy*vec2(1.0,1.0),0.0,1.0);uv0=T0;uv1=T1;color=COLOR_;
 float d=P.z; fogColor=vec4(0.72,0.82,0.95,clamp((d-0.35)/0.6,0.0,1.0));}
'''
def prog(fragpath):
    src=comp.includes(open(fragpath).read(),'/tmp/apkx/assets').replace('// __multiversion__','')
    pre='#version 300 es\nprecision mediump float;\n#define FOG\n'
    # engine declares these itself; our VS provides fogColor/color/uv0/uv1
    fs=comp.G.glCreateShader(0x8B30);b=(pre+src).encode();p=C.c_char_p(b);G.glShaderSource(fs,1,C.byref(p),None);G.glCompileShader(fs)
    ok=C.c_int();G.glGetShaderiv(fs,0x8B81,C.byref(ok));assert ok.value,'frag fail'
    vs=G.glCreateShader(0x8B31);b=VS.encode();p=C.c_char_p(b);G.glShaderSource(vs,1,C.byref(p),None);G.glCompileShader(vs)
    G.glGetShaderiv(vs,0x8B81,C.byref(ok));assert ok.value,'vs fail'
    pr=G.glCreateProgram();G.glAttachShader(pr,vs);G.glAttachShader(pr,fs)
    for i,n in enumerate([b'P',b'COLOR_',b'T0',b'T1']):G.glBindAttribLocation(pr,i,n)
    G.glLinkProgram(pr);G.glGetProgramiv(pr,0x8B82,C.byref(ok));assert ok.value,'link'
    return pr
# scene: sloped ground of tiles with face shades; tile uv positions from atlas 16x? (512x256 atlas, 16px tiles -> 32x16)
def tile(tx,ty):
    return tx/32.0,ty/16.0,(tx+1)/32.0,(ty+1)/16.0
rows=[]
def quad(x0,y0,x1,y1,z,t,col,l):
    u0,v0,u1,v1=tile(*t);c=col
    r=[]
    for (x,y,u,v) in ((x0,y0,u0,v1),(x1,y0,u1,v1),(x1,y1,u1,v0),(x0,y1,u0,v0)):
        r.append([x,y,z,*c,u,v,*l])
    return [r[0],r[1],r[2],r[0],r[2],r[3]]
verts=[]
# sky band (flat color tile white tinted)
tiles=[(0,0),(1,0),(2,0),(3,0),(4,0),(5,0),(6,0),(7,0)]  # first atlas row blocks
n=16;tw=2.0/n
for i in range(n):
  for j in range(9):
    z=j/9.0*0.8+0.1
    t=tiles[(i*3+j)%len(tiles)]
    face=[1.0,0.85,0.7,0.6][ (i+j)%4]
    sky=min(1.0,0.35+0.65*(j/8.0)); blk=1.0 if (i in (5,6) and j<3) else 0.0
    col=(face*0.62+0.38*0, face*0.80, face*0.45, 1.0) if t[0]<2 else (face,face,face,1.0)
    lx=(blk*15+0.5)/16.0; ly=(sky*15+0.5)/16.0
    verts+=quad(-1+i*tw,-1+j*0.2,-1+(i+1)*tw,-1+(j+1)*0.2,z,t,col,(lx,ly))
arr=np.array(verts,np.float32)
vb=C.c_uint();G.glGenBuffers(1,C.byref(vb));G.glBindBuffer(0x8892,vb);G.glBufferData(0x8892,arr.nbytes,arr.tobytes(),0x88E4)
G.glGenVertexArrays.argtypes=[C.c_int,C.c_void_p]
vao=C.c_uint();G.glGenVertexArrays(1,C.byref(vao));G.glBindVertexArray(vao);G.glBindBuffer(0x8892,vb)
st=11*4
for i,(sz,off) in enumerate([(3,0),(4,12),(2,28),(2,36)]):
    G.glEnableVertexAttribArray(i);G.glVertexAttribPointer(i,sz,0x1406,0,st,C.c_void_p(off))
def shot(frag,out):
    pr=prog(frag);G.glUseProgram(pr)
    G.glUniform1i(G.glGetUniformLocation(pr,b'TEXTURE_0'),0);G.glUniform1i(G.glGetUniformLocation(pr,b'TEXTURE_1'),1)
    G.glViewport(0,0,W,H);G.glClearColor.argtypes=[C.c_float]*4;G.glClearColor(.45,.65,.95,1.0);G.glClear(0x4000)
    G.glDrawArrays(4,0,len(verts))
    buf=(C.c_ubyte*(W*H*4))();G.glReadPixels(0,0,W,H,0x1908,0x1401,buf)
    im=Image.frombuffer('RGBA',(W,H),bytes(buf)).transpose(Image.FLIP_TOP_BOTTOM).convert('RGB');im.save(out);return im
a=shot('/tmp/apkx/assets/shaders/renderchunk.fragment','/tmp/sh/before.png')
b=shot(sys.argv[1],'/tmp/sh/after.png')
s=Image.new('RGB',(W*2+8,H),(255,255,255));s.paste(a,(0,0));s.paste(b,(W+8,0));s.save('/tmp/sh/compare.png')
print('mean before',np.array(a).mean(),'after',np.array(b).mean())
