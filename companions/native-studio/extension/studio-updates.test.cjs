'use strict';
const test=require('node:test'), assert=require('node:assert/strict');
const fs=require('node:fs/promises'), os=require('node:os'), path=require('node:path'), crypto=require('node:crypto');
const {execFileSync}=require('node:child_process');
const up=require('./studio-updates.cjs');
const hash=b=>crypto.createHash('sha256').update(b).digest('hex');

async function fixture(t, signed=true, channel='public-preview') {
    const root=await fs.mkdtemp(path.join(os.tmpdir(),'meshlit-stage-'));
    t.after(()=>fs.rm(root,{recursive:true,force:true}));
    const profile=path.join(root,'profile');
    const key=crypto.generateKeyPairSync('ed25519');
    const policy={channel,suiteAbi:'native-studio-2.0.49',sequence:100,
        publicKey:signed?key.publicKey.export({format:'pem',type:'spki'}):null};
    await fs.writeFile(path.join(root,'extension.sha256'),hash('private baseline'));
    await fs.writeFile(path.join(root,'studio-update-policy.json'),JSON.stringify(policy));
    const s=await up.settings(root,profile);
    async function patch(sequence, from, content='native-studio') {
        const tag='v3.0.0-studio.'+sequence, file=path.join(root,tag+'.vsix');
        execFileSync('python3',['-c', "import sys,zipfile,json; z=zipfile.ZipFile(sys.argv[1],'w',zipfile.ZIP_DEFLATED); z.writestr('extension/package.json',json.dumps(dict(name=sys.argv[2],publisher='meshlit',main='./studio.cjs',version='3.0.'+sys.argv[3]))); z.close()",file,content,String(sequence)]);
        const data=await fs.readFile(file);
        const m={schema:'meshlit-studio-patch/1',extension:'meshlit.native-studio',suiteAbi:policy.suiteAbi,
            channel:policy.channel,tag,sequence,from,asset:'Meshlit-Studio.vsix',sha256:hash(data),bytes:data.length};
        const bytes=Buffer.from(JSON.stringify(m));
        const envelope={payload:bytes.toString('base64'),signature:crypto.sign(null,bytes,key.privateKey).toString('base64')};
        const meta=Buffer.from(JSON.stringify(envelope));
        const metaName='Meshlit-Studio-'+channel+'-update.json';
        const release={tag_name:tag,draft:false,assets:[[m.asset,data],[metaName,meta]].map(([name,b])=>
            ({name,state:'uploaded',size:b.length,digest:'sha256:'+hash(b)}))};
        const get=async url=>url.includes('api.github.com') ? Buffer.from(JSON.stringify([release])) : url.endsWith('.json') ? meta : data;
        return {get,data,release,m,envelope};
    }
    return {s,root,profile,patch};
}

test('official announcements work without a signing key; auto is off and Android-only releases are filtered',async t=>{
    const {s,patch}=await fixture(t,false,'private-preview');
    const a=await patch(101,[s.base]);
    const result=await up.check(s,async()=>Buffer.from(JSON.stringify([
        {tag_name:'v4.0.0',draft:false,assets:[{name:'Meshlit.apk',state:'uploaded'}]},a.release])));
    assert.equal(result.notes.tag,a.m.tag);
    assert.match(result.reason,/private development/);
    assert.equal(result.candidate,undefined);
    assert.equal((await up.state(s)).auto,false);
    await assert.rejects(up.stage(s,a,false,a.get),/no pinned/);
});
test('signed channel stages once, verifies cache on restart, rolls back, holds and rejects replay',async t=>{
    const {s,patch}=await fixture(t);
    const a=await patch(101,[s.base]), b=await patch(102,[a.m.sha256]);
    const found=await up.check(s,a.get);
    assert.equal(found.candidate.m.sha256,a.m.sha256);
    await assert.rejects(up.stage(s,a,true,a.get),/held, obsolete/);
    const both=await Promise.allSettled([up.stage(s,a,false,a.get),up.stage(s,a,false,a.get)]);
    assert.equal(both.filter(x=>x.status==='fulfilled').length,1);
    assert.equal(await up.selected(s),a.m.sha256);
    assert.match((await up.check(s,b.get)).reason,/staged/);
    await fs.writeFile(path.join(s.profile,'installed-extension'),a.m.sha256);
    await up.change(s,st=>({...st,auto:true}));
    await up.stage(s,b,true,b.get);
    assert.equal(await up.selected(s),b.m.sha256);
    await up.rollback(s);
    assert.equal(await up.selected(s),a.m.sha256);
    assert.equal((await up.state(s)).hold,true);
    const newer=await patch(103,[a.m.sha256]);
    await assert.rejects(up.stage(s,newer,true,newer.get),/held/);
    await up.change(s,st=>({...st,hold:false}));
    assert.equal((await up.check(s,b.get)).candidate,undefined);
    await up.stage(s,newer,true,newer.get);
    await fs.writeFile(path.join(s.dir,newer.m.sha256+'.vsix'),'corrupted');
    assert.equal(await up.selected(s),a.m.sha256);
    assert.equal((await up.state(s)).hold,true);
});
test('wrong key, wrong extension, bad GitHub metadata, incompatible base and corrupt transfer preserve selected state',async t=>{
    const {s,patch}=await fixture(t), a=await patch(101,[s.base]);
    const bad={...a,envelope:{...a.envelope,signature:Buffer.alloc(64).toString('base64')}};
    await assert.rejects(up.stage(s,bad,false,a.get),/signature/);
    const other=await patch(102,[s.base],'not-studio');
    await assert.rejects(up.stage(s,other,false,other.get),/does not contain/);
    const old=await patch(99,[s.base]);
    await assert.rejects(up.stage(s,old,false,old.get),/incompatible/);
    const unrelated=await patch(103,[hash('other build')]);
    assert.equal((await up.check(s,unrelated.get)).candidate,undefined);
    await assert.rejects(up.stage(s,a,false,async()=>Buffer.from('bad')), /content verification/);
    a.release.assets[0].digest='sha256:'+hash('wrong');
    await assert.rejects(up.check(s,a.get),/disagrees/);
    assert.equal(await up.selected(s),s.base);
});

test('private channel reads and stages only the mounted inbox, including offline rollback',async t=>{
    const {s,root,patch}=await fixture(t,true,'private-preview');
    const a=await patch(101,[s.base]);
    await assert.rejects(up.stage(s,a,false,a.get),/require an operator-configured inbox/);
    const inbox=path.join(root,'private share');
    s.policy.inbox=inbox;
    const dir=path.join(inbox,a.m.tag);
    await fs.mkdir(dir,{recursive:true});
    await fs.writeFile(path.join(dir,'Meshlit-Studio-private-preview-update.json'),JSON.stringify(a.envelope));
    await fs.writeFile(path.join(dir,a.m.asset),a.data);
    const noNetwork=async()=>{throw Error('unexpected network access');};
    const result=await up.check(s,noNetwork);
    assert.equal(result.candidate.m.sha256,a.m.sha256);
    await up.stage(s,result.candidate,false,noNetwork);
    assert.equal(await up.selected(s),a.m.sha256);
    await up.rollback(s);
    assert.equal(await up.selected(s),s.base);
    assert.equal((await up.state(s)).hold,true);
});
