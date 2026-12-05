import zipfile,sys,io
sys.path.insert(0,'/tmp/a'); sys.path.insert(0,'/tmp/v')
import sign2,mkaxml
base=sys.argv[1]; out=sys.argv[2]
src=zipfile.ZipFile(base)
tmp=io.BytesIO(); z=zipfile.ZipFile(tmp,'w')
for i in src.infolist():
    if i.filename.startswith('META-INF/') or i.is_dir(): continue
    d=src.read(i.filename)
    if i.filename=='assets/images/items-opaque.tga': d=open('/tmp/tx/items-opaque.tga','rb').read()
    if i.filename=='AndroidManifest.xml':
        d=mkaxml.patch(d,'voicechat.VoiceApp',['android.permission.RECORD_AUDIO','android.permission.MODIFY_AUDIO_SETTINGS','android.permission.REQUEST_INSTALL_PACKAGES'],int(sys.argv[3]),'voicechat.RelaunchReceiver','android.intent.action.MY_PACKAGE_REPLACED')
    zi=zipfile.ZipInfo(i.filename,i.date_time); zi.compress_type=i.compress_type; zi.external_attr=i.external_attr; z.writestr(zi,d)
zi=zipfile.ZipInfo('classes2.dex',(2026,12,5,0,0,0)); zi.compress_type=8; zi.external_attr=0o644<<16
z.writestr(zi,open('/tmp/v/dexout/classes.dex','rb').read())
z.close(); open('/tmp/v/stage.apk','wb').write(tmp.getvalue())
sign2.build('/tmp/v/stage.apk',out)
print('built',out)
