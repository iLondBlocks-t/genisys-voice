import ctypes as C, os, sys, re
os.environ['EGL_PLATFORM']='surfaceless'
E=C.CDLL('libEGL.so.1'); G=C.CDLL('libGLESv2.so.2')
E.eglGetDisplay.restype=C.c_void_p
d=C.c_void_p(E.eglGetDisplay(C.c_void_p(0))); mj=C.c_int();mn=C.c_int(); E.eglInitialize(d,C.byref(mj),C.byref(mn)); E.eglBindAPI(0x30A0)
cfg=C.c_void_p();n=C.c_int(); E.eglChooseConfig(d,(C.c_int*5)(0x3040,0x40,0x3033,1,0x3038),C.byref(cfg),1,C.byref(n))
E.eglCreateContext.restype=C.c_void_p; ctx=E.eglCreateContext(d,cfg,C.c_void_p(0),(C.c_int*3)(0x3098,3,0x3038))
E.eglCreatePbufferSurface.restype=C.c_void_p; sf=E.eglCreatePbufferSurface(d,cfg,(C.c_int*5)(0x3057,64,0x3056,64,0x3038))
E.eglMakeCurrent(d,C.c_void_p(sf),C.c_void_p(sf),C.c_void_p(ctx))
G.glCreateShader.restype=C.c_uint
def includes(src, root):
    def rep(m): return open(os.path.join(root,m.group(1))).read()
    return re.sub(r'#include "([^"]+)"', rep, src)
def compile(path, root, defines, frag):
    src=open(path).read(); src=includes(src, root)
    pre=('#version 100\n' if os.environ.get('V100') else '#version 300 es\n')+('precision mediump float;\n' if frag else 'precision highp float;\n')+'#define MAT4 mat4\n#define POS4 highp vec4\n#define POS3 highp vec3\n'+''.join('#define %s\n'%x for x in defines)
    src=src.replace('// __multiversion__','')
    s=G.glCreateShader(0x8B30 if frag else 0x8B31)
    b=(pre+src).encode(); p=C.c_char_p(b); G.glShaderSource(s,1,C.byref(p),None); G.glCompileShader(s)
    ok=C.c_int(); G.glGetShaderiv(s,0x8B81,C.byref(ok))
    log=C.create_string_buffer(4096); G.glGetShaderInfoLog(s,4096,None,log)
    return ok.value, log.value.decode()
if __name__=='__main__':
    root=sys.argv[1]
    for f,fr in (('renderchunk.vertex',0),('renderchunk.fragment',1)):
        for df in ([],['FOG'],['FOG','FANCY','NEAR_WATER','BLEND'],['ALPHA_TEST','SEASONS','FOG'],['TEXEL_AA','TEXEL_AA_FEATURE','ATLAS_TEXTURE','FOG']):
            print(f,df,compile(os.path.join(root,'shaders',f),os.path.join(root,'shaders').rsplit('/shaders',1)[0],df,fr))
