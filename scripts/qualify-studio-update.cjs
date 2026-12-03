#!/usr/bin/env node
'use strict';
// Exercise the real native selector and editor CLI. The test shim omits launching a second desktop window.
const fs=require('node:fs/promises'), path=require('node:path'), os=require('node:os'), crypto=require('node:crypto');
const {execFileSync}=require('node:child_process');
const assert=require('node:assert/strict');
const up=require('../companions/native-studio/extension/studio-updates.cjs');
const sha=bytes=>crypto.createHash('sha256').update(bytes).digest('hex');
async function main() {
    const [rustc,editor,cli,initial,candidate,receipt]=process.argv.slice(2);
    if(!receipt || process.platform!=='darwin') throw Error('On macOS supply RUSTC EDITOR_EXECUTABLE EDITOR_CLI_JS BASE_VSIX PATCH_VSIX NEW_RECEIPT');
    const tmp=await fs.mkdtemp(path.join(os.tmpdir(),'studio-native-updater-'));
    try {
        const suite=path.join(tmp,'suite'), check=path.join(tmp,'self-test'), inbox=path.join(tmp,'local inbox'),
            launcher=path.join(suite,'Meshlit.app/Contents/MacOS/Meshlit'),
            workbench=path.join(suite,'editor/Meshlit Studio.app/Contents'),
            key=crypto.generateKeyPairSync('ed25519'), keyfile=path.join(tmp,'fixture-signing-key.pem');
        await fs.mkdir(path.dirname(launcher),{recursive:true}); await fs.mkdir(check);
        await fs.mkdir(path.join(workbench,'MacOS'),{recursive:true});
        await fs.mkdir(path.join(workbench,'Resources/app/out'),{recursive:true});
        await fs.symlink(path.resolve(cli),path.join(workbench,'Resources/app/out/cli.js'));
        await fs.writeFile(path.join(workbench,'MacOS/Meshlit'),'#!/bin/sh\nif [ "$ELECTRON_RUN_AS_NODE" = 1 ]; then exec "$MESHLIT_QUAL_EDITOR" "$@"; fi\nexit 0\n',{mode:0o755});
        const policyFile=path.join(suite,'studio-update-policy.json');
        await fs.writeFile(policyFile,JSON.stringify({channel:'private-preview',suiteAbi:'native-studio-2.0.49',
            sequence:100,publicKey:key.publicKey.export({format:'pem',type:'spki'}),inbox}));
        await fs.writeFile(keyfile,key.privateKey.export({format:'pem',type:'pkcs8'}),{mode:0o600});
        const base=sha(await fs.readFile(initial)), digest=sha(await fs.readFile(candidate));
        await fs.copyFile(initial,path.join(suite,'meshlit-native.vsix'));
        await fs.writeFile(path.join(suite,'extension.sha256'),base);
        await fs.copyFile(require.resolve('../companions/native-studio/extension/studio-updates.cjs'),path.join(suite,'studio-updates.cjs'));
        execFileSync(rustc,['--edition','2021',path.join(__dirname,'../companions/native-studio/launcher.rs'),'-o',launcher]);
        execFileSync(process.execPath,[path.join(__dirname,'sign-studio-patch.cjs'),policyFile,'v3.0.0-studio.101','101',candidate,inbox,initial],
            {env:{...process.env,MESHLIT_STUDIO_SIGNING_KEY:keyfile}});
        const profile=path.join(check,'profile'), s=await up.settings(suite,profile), trace=[];
        async function launch(expected) {
            execFileSync(launcher,['--self-test-home',check],{env:{...process.env,MESHLIT_QUAL_EDITOR:path.resolve(editor)},timeout:180000});
            assert.equal((await fs.readFile(path.join(profile,'installed-extension'),'utf8')).trim(),expected);
            const ext=path.join(profile,'extensions',(await fs.readdir(path.join(profile,'extensions'))).find(n=>n.startsWith('meshlit.native-studio-')));
            const installed=sha(await fs.readFile(path.join(ext,'studio.cjs')));
            const source=expected===base?initial:candidate;
            const archived=execFileSync('python3',['-c',"import sys,hashlib,zipfile; print(hashlib.sha256(zipfile.ZipFile(sys.argv[1]).read('extension/studio.cjs')).hexdigest())",source],{encoding:'utf8'}).trim();
            assert.equal(installed,archived);
            trace.push({selectedVsix:expected,installedEntrypoint:installed});
        }
        await launch(base);
        const offline=async()=>{throw Error('Private update attempted a network request');};
        await up.change(s, st=>({...st,auto:true}));
        const result=await up.check(s,offline); await up.stage(s,result.candidate,true,offline); await launch(digest);
        await up.rollback(s); await launch(base);
        const state=await up.state(s); assert.equal(state.hold,true);
        assert.equal((await up.check(s,offline)).candidate,undefined);
        await fs.writeFile(receipt,JSON.stringify({platform:process.platform,arch:process.arch,
            method:'Use an ephemeral test-only signing key and a local private inbox. Compile the native Rust launcher and exercise its bundled Node selector and real VSCodium VSIX installer across three isolated launches. The GUI branch of the test editor shim exits without opening a window.',
            optInAuto:true,releaseSequence:101,privateUpdateNetworkRequests:0,rollbackHold:state.hold,blockedReplay:true,
            signer:'ephemeral fixture only',updateHelperSha256:sha(await fs.readFile(path.join(suite,'studio-updates.cjs'))),
            rustLauncherSourceSha256:sha(await fs.readFile(path.join(__dirname,'../companions/native-studio/launcher.rs'))),stages:trace},null,2)+'\n',{flag:'wx'});
    } finally {await fs.rm(tmp,{recursive:true,force:true});}
}
main().catch(err=>{console.error(err);process.exitCode=1;});
