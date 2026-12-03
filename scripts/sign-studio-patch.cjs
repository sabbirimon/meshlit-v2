#!/usr/bin/env node
'use strict';
const fs=require('node:fs/promises'), path=require('node:path'), crypto=require('node:crypto');
const {policy,signedManifest,verifyExtension}=require('../companions/native-studio/extension/studio-updates.cjs');
async function main() {
    const [config,tag,number,vsix,inbox,...from]=process.argv.slice(2);
    const keyFile=process.env.MESHLIT_STUDIO_SIGNING_KEY;
    if (!keyFile || !config || !tag || !number || !vsix || !inbox || !from.length)
        throw Error('Set MESHLIT_STUDIO_SIGNING_KEY to the private Ed25519 key path; supply POLICY TAG SEQUENCE VSIX STAGING_DIRECTORY FROM_VSIX [FROM_VSIX...]');
    const p=policy(JSON.parse(await fs.readFile(config,'utf8')));
    const data=await fs.readFile(vsix), sha=b=>crypto.createHash('sha256').update(b).digest('hex');
    verifyExtension(data);
    const m={schema:'meshlit-studio-patch/1',extension:'meshlit.native-studio',suiteAbi:p.suiteAbi,channel:p.channel,
        tag,sequence:Number(number),from:await Promise.all(from.map(async file=>sha(await fs.readFile(file)))),
        asset:'Meshlit-Studio.vsix',sha256:sha(data),bytes:data.length};
    const payload=Buffer.from(JSON.stringify(m));
    const envelope={payload:payload.toString('base64'),signature:crypto.sign(null,payload,await fs.readFile(keyFile)).toString('base64')};
    signedManifest(envelope,p); // also checks the private key corresponds to the pinned public key
    if(m.from.includes(m.sha256)) throw Error('New patch is identical to a base archive');
    await fs.mkdir(inbox,{recursive:true});
    const tmp=await fs.mkdtemp(path.join(inbox,'.signing-'));
    try {
        await fs.writeFile(path.join(tmp,m.asset),data);
        await fs.writeFile(path.join(tmp,'Meshlit-Studio-'+p.channel+'-update.json'),JSON.stringify(envelope)+'\n');
        await fs.rename(tmp,path.join(inbox,tag));
    } finally {await fs.rm(tmp,{recursive:true,force:true});}
    console.log(JSON.stringify({tag,channel:p.channel,sequence:m.sequence,sha256:m.sha256}));
}
main().catch(err=>{console.error(err.message);process.exitCode=1;});
