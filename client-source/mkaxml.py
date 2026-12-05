import struct,sys
sys.path.insert(0,'/tmp/v'); import axml
def enc_pool(strs,flags=0):
    n=len(strs); data=b''; offs=[]
    for s in strs:
        offs.append(len(data)); u=s.encode('utf-16le'); data+=struct.pack('<H',len(s))+u+b'\0\0'
    while len(data)%4: data+=b'\0'
    ss=28+4*n; size=ss+len(data)
    return struct.pack('<HHIIIIII',1,28,size,n,0,flags,ss,0)+b''.join(struct.pack('<I',o) for o in offs)+data
def patch(manifest,app_cls,perms,version_code=None,receiver=None,action=None):
    ch=axml.parse(manifest)
    assert ch[0][0]==1
    sp,fl=axml.strpool(ch[0][1]); assert fl==0
    sp=list(sp); idx={}
    for s in [app_cls]+perms+([receiver,action] if receiver else []):
        if s not in sp: sp.append(s)
        idx[s]=sp.index(s)
    out=[]; names=lambda c: sp[struct.unpack('<i',c[20:24])[0]]
    perm_done=False; i=1
    chunks=[c for _,c in ch[1:]]; types=[t for t,_ in ch[1:]]
    res=[]
    k=0
    # find an existing uses-permission start/end pair to clone
    tmpl=None
    for j,(t,c) in enumerate(zip(types,chunks)):
        if t==0x102 and names(c)=='uses-permission': tmpl=(c,chunks[j+1]); last=j+1
    assert tmpl
    name_idx=sp.index('name')
    for j,(t,c) in enumerate(zip(types,chunks)):
        if t==0x102 and names(c)=='application':
            hdr=c[:36]; ns,nm,ao,asz,acnt,ii,ci,si=struct.unpack('<iiHHHHHH',c[16:36])
            attrs=[c[36+a*20:56+a*20] for a in range(acnt)]
            names_a=[sp[struct.unpack('<i',a[4:8])[0]] for a in attrs]
            assert 'name' not in names_a
            android_ns=struct.unpack('<i',attrs[0][0:4])[0]
            new=struct.pack('<iiiHBBI',android_ns,name_idx,idx[app_cls],8,0,3,idx[app_cls])
            pos=names_a.index('icon')+1 if 'icon' in names_a else 0
            attrs.insert(pos,new)
            body=b''.join(attrs)+c[36+acnt*20:]
            h=bytearray(c[:36]); struct.pack_into('<H',h,28,acnt+1); struct.pack_into('<I',h,4,36+len(body)); struct.pack_into('<H',h,34,0)
            # idIndex/classIndex/styleIndex are 1-based attr positions; reset to 0 (none) unless present
            c=bytes(h)+body
        if version_code is not None and t==0x102 and names(c)=='manifest':
            c=bytearray(c); acnt=struct.unpack('<H',c[28:30])[0]; done=False
            for a in range(acnt):
                o=36+a*20; anm=struct.unpack('<i',c[o+4:o+8])[0]
                if sp[anm]=='versionCode':
                    struct.pack_into('<I',c,o+16,version_code); done=True
            assert done; c=bytes(c)
        if receiver and t==0x103 and names(c)=='application':
            def start(nm,attrs):
                body=b''.join(attrs)
                h=struct.pack('<HHIII',0x102,16,36+len(body),1,0xffffffff)+struct.pack('<iiHHHHHH',-1,sp.index(nm),20,20,len(attrs),0,0,0)
                return (0x102,h+body)
            def end(nm): return (0x103,struct.pack('<HHIII',0x103,16,24,1,0xffffffff)+struct.pack('<ii',-1,sp.index(nm)))
            ans=None
            for tt,cc in zip(types,chunks):
                if tt==0x102 and names(cc)=='application':
                    ans=struct.unpack('<i',cc[36:40])[0]; break
            def at(v): return struct.pack('<iiiHBBI',ans,name_idx,idx[v],8,0,3,idx[v])
            res.append(start('receiver',[at(receiver)])); res.append(start('intent-filter',[])); res.append(start('action',[at(action)]))
            res.append(end('action')); res.append(end('intent-filter')); res.append(end('receiver'))
        res.append((t,c))
        if j==last:
            for p in perms:
                s,e=tmpl
                s2=bytearray(s); a=bytearray(s2[36:56]); struct.pack_into('<i',a,8,idx[p]); struct.pack_into('<I',a,16,idx[p]); s2[36:56]=a
                res.append((0x102,bytes(s2))); res.append((0x103,e))
    body=enc_pool(sp)
    rest=b''.join(c for t,c in res)
    # old resmap stays right after pool: chunks list includes it as first of res
    total=8+len(body)+len(rest)
    return struct.pack('<HHI',3,8,total)+body+rest
if __name__=='__main__':
    m=open(sys.argv[1],'rb').read()
    open(sys.argv[2],'wb').write(patch(m,'voicechat.VoiceApp',['android.permission.RECORD_AUDIO','android.permission.MODIFY_AUDIO_SETTINGS']))
