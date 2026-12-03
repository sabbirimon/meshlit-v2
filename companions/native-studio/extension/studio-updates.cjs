'use strict';
const fs = require('node:fs/promises');
const path = require('node:path');
const os = require('node:os');
const crypto = require('node:crypto');
const {inflateRawSync} = require('node:zlib');

const repo = 'sabbirimon/meshlit';
const api = 'https://api.github.com/repos/' + repo + '/releases?per_page=50';
const patchName = 'Meshlit-Studio.vsix';
const hash = data => crypto.createHash('sha256').update(data).digest('hex');
const digest = s => typeof s === 'string' && /^[a-f0-9]{64}$/.test(s);
const tagOK = s => typeof s === 'string' && /^v[0-9][0-9a-zA-Z.-]{0,78}$/.test(s);
const limit = 64 * 1024 * 1024;
const channelName = c => 'Meshlit-Studio-' + c + '-update.json';
const initial = {head: null, previous: null, maximum: 0, hold: false, auto: false};
const defaultPolicy = {channel: 'private-preview', suiteAbi: 'native-studio-2.0.49', sequence: 2026120301, publicKey: null};

function policy(p) {
    if (!p || !/^[a-z0-9-]{1,40}$/.test(p.channel) || !/^[A-Za-z0-9.-]{1,80}$/.test(p.suiteAbi) ||
        !Number.isSafeInteger(p.sequence) || p.sequence < 0) throw Error('Invalid native Studio release policy');
    if (p.publicKey !== null && (typeof p.publicKey !== 'string' ||
        crypto.createPublicKey(p.publicKey).asymmetricKeyType !== 'ed25519')) throw Error('Expected an Ed25519 release verification key');
    if (p.inbox != null && (typeof p.inbox !== 'string' || (!path.isAbsolute(p.inbox) && !path.win32.isAbsolute(p.inbox))))
        throw Error('Studio patch inbox must be an absolute operator-configured path');
    return p;
}
function signedManifest(envelope, p) {
    if (!p.publicKey) throw Error('This suite has no pinned Studio patch signing key');
    if (typeof envelope.payload !== 'string' || typeof envelope.signature !== 'string') throw Error('Invalid signed patch envelope');
    const bytes = Buffer.from(envelope.payload, 'base64');
    if (!crypto.verify(null, bytes, p.publicKey, Buffer.from(envelope.signature, 'base64'))) throw Error('Studio release signature did not verify');
    const m = JSON.parse(bytes.toString('utf8'));
    if (m.schema !== 'meshlit-studio-patch/1' || m.extension !== 'meshlit.native-studio' ||
        !tagOK(m.tag) || !digest(m.sha256) || !Number.isSafeInteger(m.sequence) || !Array.isArray(m.from) ||
        !m.from.length || m.from.length > 128 || !m.from.every(digest) || m.asset !== patchName ||
        !Number.isSafeInteger(m.bytes) || m.bytes < 1 || m.bytes > limit) throw Error('Signed patch is incompatible with this native Studio build');
    if (m.channel !== p.channel || m.suiteAbi !== p.suiteAbi || m.sequence <= p.sequence)
        throw Object.assign(Error('Signed patch is incompatible with this native Studio build'), {code:'INCOMPATIBLE_PATCH'});
    return m;
}
async function readLimited(url, max, signal) {
    const headers = {'User-Agent': 'Meshlit-Studio-Updater', Accept: 'application/json, application/octet-stream'};
    let current = new URL(url);
    for (let redirects = 0; redirects < 5; redirects++) {
        if (current.protocol !== 'https:' || current.username || current.password || current.port ||
            !['api.github.com','github.com','release-assets.githubusercontent.com','objects.githubusercontent.com'].includes(current.hostname))
            throw Error('Unexpected Studio release download destination');
        const res = await fetch(current, {headers, redirect: 'manual', signal});
        if ([301,302,303,307,308].includes(res.status)) {
            await res.body?.cancel();
            const next = res.headers.get('location');
            if (!next) throw Error('Studio release redirect has no destination');
            current = new URL(next, current);
            continue;
        }
        if (!res.ok) { await res.body?.cancel(); throw Error('Studio release service returned ' + res.status); }
        if (Number(res.headers.get('content-length')) > max) { await res.body.cancel(); throw Error('Studio release exceeds the download limit'); }
        const chunks = [];
        let n = 0;
        for await (const part of res.body) {
            n += part.length;
            if (n > max) throw Error('Studio release exceeds the download limit');
            chunks.push(part);
        }
        return Buffer.concat(chunks, n);
    }
    throw Error('Too many Studio release redirects');
}
function assetUrl(tag, name) {
    return 'https://github.com/' + repo + '/releases/download/' + tag + '/' + name;
}
function officialReleases(rows) {
    return rows.filter(r => !r.draft && tagOK(r.tag_name) && Array.isArray(r.assets) &&
        r.assets.some(a => a.name === patchName && a.state === 'uploaded'));
}
function verifyExtension(bytes) {
    // Inspect only the manifest in the ZIP central directory. The editor performs installation.
    const end = bytes.lastIndexOf(Buffer.from([0x50,0x4b,0x05,0x06]));
    if (end < 0 || end + 22 > bytes.length || end + 22 + bytes.readUInt16LE(end+20) !== bytes.length)
        throw Error('Invalid Studio VSIX directory');
    const count = bytes.readUInt16LE(end+10);
    let offset = bytes.readUInt32LE(end+16), found = false;
    for (let i=0; i<count; i++) {
        if (offset + 46 > end || bytes.readUInt32LE(offset) !== 0x02014b50) throw Error('Invalid Studio VSIX entry');
        const nameBytes = bytes.readUInt16LE(offset+28), nameEnd = offset+46+nameBytes;
        const next = nameEnd+bytes.readUInt16LE(offset+30)+bytes.readUInt16LE(offset+32);
        if (next > end) throw Error('Invalid Studio VSIX entry length');
        if (bytes.toString('utf8',offset+46,nameEnd) === 'extension/package.json') {
            if (found) throw Error('Duplicate Studio VSIX manifest');
            const local = bytes.readUInt32LE(offset+42), method = bytes.readUInt16LE(offset+10);
            if (local+30 > offset || bytes.readUInt32LE(local) !== 0x04034b50 || (bytes.readUInt16LE(offset+8)&1))
                throw Error('Invalid Studio VSIX manifest header');
            const start=local+30+bytes.readUInt16LE(local+26)+bytes.readUInt16LE(local+28);
            const size = bytes.readUInt32LE(offset+20), expanded = bytes.readUInt32LE(offset+24);
            if (expanded>131072 || size>131072 || start+size>bytes.readUInt32LE(end+16) || ![0,8].includes(method))
                throw Error('Invalid Studio VSIX manifest size or compression');
            const compressed=bytes.subarray(start,start+size);
            const data=method===8 ? inflateRawSync(compressed,{maxOutputLength:131072}) : compressed;
            if(data.length!==expanded) throw Error('Invalid Studio VSIX manifest size');
            const m=JSON.parse(data);
            if(m.publisher !== 'meshlit' || m.name !== 'native-studio' || m.main !== './studio.cjs')
                throw Error('VSIX does not contain the Meshlit native Studio interface');
            found=true;
        }
        offset=next;
    }
    if(!found || offset!==end) throw Error('Missing or invalid Studio VSIX manifest');
}
async function immutable(file, data) {
    const tmp = file + '.' + crypto.randomUUID() + '.tmp';
    try {
        await fs.writeFile(tmp, data, {flag:'wx', mode:0o600});
        await fs.link(tmp, file);
    } finally { await fs.rm(tmp, {force:true}); }
}
async function optional(file) {
    try {return await fs.readFile(file,'utf8');} catch (err) {if(err.code === 'ENOENT') return null; throw err;}
}
async function settings(root, profile) {
    const base = (await fs.readFile(path.join(root,'extension.sha256'),'utf8')).trim();
    if (!digest(base)) throw Error('Invalid bundled Studio extension fingerprint');
    const source = await optional(path.join(root,'studio-update-policy.json'));
    return {root, profile, base, dir: path.join(profile,'updates',base), policy: policy(source ? JSON.parse(source) : defaultPolicy)};
}
async function state(s) {
    let names;
    try {names = await fs.readdir(s.dir);} catch (err) {if (err.code === 'ENOENT') return {id:0, ...initial}; throw err;}
    const last = names.filter(n => /^state-[0-9]{12}\.json$/.test(n)).sort().pop();
    if (!last) return {id:0, ...initial};
    const st = JSON.parse(await fs.readFile(path.join(s.dir,last),'utf8'));
    if (![st.head,st.previous].every(v => v === null || digest(v)) || typeof st.auto !== 'boolean' ||
        typeof st.hold !== 'boolean' || !Number.isSafeInteger(st.maximum) || st.maximum < 0)
        throw Error('Invalid Studio update state');
    return {...st, id: Number(last.slice(6,18))};
}
// An immutable numbered snapshot is the commit point. A concurrent writer must re-read and retry.
async function change(s, transition) {
    await fs.mkdir(s.dir, {recursive:true,mode:0o700});
    for (let retry = 0; retry < 8; retry++) {
        const before = await state(s);
        const next = transition(before);
        const name = 'state-' + String(before.id + 1).padStart(12,'0') + '.json';
        try {await immutable(path.join(s.dir,name),JSON.stringify(next)); return next;}
        catch (err) {if (err.code !== 'EEXIST') throw err;}
    }
    throw Error('Another Studio window updated the state; try again');
}
async function cached(s, id) {
    if (id === null || id === s.base) return s.base;
    if (!digest(id)) throw Error('Invalid stored Studio artifact identifier');
    const envelope = JSON.parse(await fs.readFile(path.join(s.dir,id+'.json'),'utf8'));
    const m = signedManifest(envelope,s.policy);
    const file = path.join(s.dir,id+'.vsix');
    if (id !== m.sha256 || (await fs.stat(file)).size !== m.bytes) throw Error('Stored Studio patch failed verification');
    const data=await fs.readFile(file);
    if(hash(data)!==id) throw Error('Stored Studio patch failed verification');
    verifyExtension(data);
    return id;
}
async function rollback(s) {
    const before = await state(s);
    if (!before.head) throw Error('Studio is already using the bundled extension');
    const keep = await cached(s, before.previous).catch(() => s.base);
    return change(s, now => {
        if (now.head !== before.head) throw Error('Studio selection changed; check again');
        return {...now, head:keep === s.base ? null : keep, previous:null, hold:true};
    });
}
async function selected(s) {
    const st = await state(s);
    try {return await cached(s,st.head);}
    catch {await rollback(s); return cached(s,(await state(s)).head);}
}
const publicChannel = s => ['stable','public-preview'].includes(s.policy.channel);
async function localAsset(s,tag,name,max) {
    if (!tagOK(tag) || ![patchName,channelName(s.policy.channel)].includes(name)) throw Error('Invalid Studio inbox asset');
    const inbox = await fs.realpath(s.policy.inbox);
    const file = await fs.realpath(path.join(inbox,tag,name));
    if (!file.startsWith(inbox+path.sep)) throw Error('Patch asset points outside the configured inbox');
    const handle = await fs.open(file,'r');
    try {
        const info = await handle.stat();
        if (!info.isFile() || info.size < 1 || info.size > max) throw Error('Studio inbox asset exceeds its size limit');
        const data=Buffer.alloc(info.size);
        let offset=0;
        while(offset<data.length) {
            const {bytesRead}=await handle.read(data,offset,data.length-offset,offset);
            if (!bytesRead) throw Error('Studio inbox asset changed during transfer');
            offset+=bytesRead;
        }
        return data;
    } finally {await handle.close();}
}
async function publicListing(get) {
    return officialReleases(JSON.parse((await get(api,4<<20,AbortSignal.timeout(60000))).toString('utf8')));
}
function notesFor(releases) {
    return releases[0] ? {tag: releases[0].tag_name, url:'https://github.com/'+repo+'/releases/tag/'+releases[0].tag_name} : null;
}
async function check(s, get=readLimited) {
    const st = await state(s), signal = AbortSignal.timeout(60000);
    let notes = null, entries;
    const installed = (await optional(path.join(s.profile,'installed-extension')))?.trim();
    if ((st.head && installed !== st.head) || (!st.head && st.hold && installed && installed !== s.base))
        return {notes,reason:'A Studio change is staged. Fully quit and reopen the native suite to activate it.'};
    if (s.policy.inbox) {
        if (!s.policy.publicKey) return {notes,reason:'The private inbox requires a pinned Studio patch signing key.'};
        const files=await fs.readdir(s.policy.inbox,{withFileTypes:true});
        entries=files.filter(e=>e.isDirectory() && tagOK(e.name)).map(e=>({tag:e.name}));
        if(entries.length>256) throw Error('Studio patch inbox contains too many releases');
    } else {
        const releases=await publicListing(get);
        notes=notesFor(releases);
        if (!publicChannel(s)) return {notes,reason:'This private development build requires an operator-configured signed patch inbox. Public VSIX releases are announcements only.'};
        if (!s.policy.publicKey) return {notes,reason:'No signed patch channel is configured for this build.'};
        entries=releases.slice(0,12).map(release=>({tag:release.tag_name,release}));
    }
    let best;
    for (const {tag,release} of entries) {
        const name=channelName(s.policy.channel);
        let raw;
        if (release) {
            const meta=release.assets.find(a=>a.name===name && a.state==='uploaded');
            if(!meta) continue;
            if(!Number.isSafeInteger(meta.size) || meta.size<1 || meta.size>65536) throw Error('Invalid signed release manifest size');
            raw=await get(assetUrl(tag,name),65536,signal);
            if(raw.length!==meta.size || meta.digest!=='sha256:'+hash(raw)) throw Error('Published Studio manifest digest mismatch');
        } else {
            try {raw=await localAsset(s,tag,name,65536);} catch(err) {if(err.code==='ENOENT') continue; throw err;}
        }
        const envelope=JSON.parse(raw);
        let m;
        try {m=signedManifest(envelope,s.policy);} catch(err) {if(err.code==='INCOMPATIBLE_PATCH') continue; throw err;}
        if(m.tag!==tag) throw Error('Signed Studio tag disagrees with its release directory');
        if(release) {
            const artifact=release.assets.find(a=>a.name===m.asset && a.state==='uploaded');
            if(artifact?.size!==m.bytes || artifact.digest!=='sha256:'+m.sha256) throw Error('Signed Studio patch disagrees with official release assets');
        }
        if(m.sequence<=Math.max(st.maximum,s.policy.sequence) || !m.from.includes(st.head || s.base)) continue;
        if(!best || m.sequence>best.m.sequence) best={m,envelope};
    }
    return {notes,candidate:best,reason:best ? undefined : 'No newer signed patch names this exact build and channel as a compatible base.'};
}
async function stage(s, candidate, automatic, get=readLimited) {
    const m = signedManifest(candidate.envelope,s.policy);
    function eligible(st) {
        if (st.hold || (automatic && !st.auto) || m.sequence <= Math.max(st.maximum,s.policy.sequence) || !m.from.includes(st.head || s.base))
            throw Error('Studio patch is held, obsolete, or incompatible with the current selection');
    }
    const current=await state(s);
    eligible(current);
    const installed=(await optional(path.join(s.profile,'installed-extension')))?.trim();
    if(current.head && installed!==current.head) throw Error('Activate the staged Studio patch before staging another');
    if (!s.policy.inbox && !publicChannel(s)) throw Error('Private Studio patches require an operator-configured inbox');
    const bytes = s.policy.inbox ? await localAsset(s,m.tag,m.asset,m.bytes) :
        await get(assetUrl(m.tag,m.asset),m.bytes,AbortSignal.timeout(180000));
    if (bytes.length !== m.bytes || hash(bytes) !== m.sha256) throw Error('Studio patch failed content verification');
    verifyExtension(bytes);
    await fs.mkdir(s.dir,{recursive:true,mode:0o700});
    for (const [name, content] of [[m.sha256+'.vsix',bytes],[m.sha256+'.json',JSON.stringify(candidate.envelope)]]) {
        try {await immutable(path.join(s.dir,name),content);} catch(err) {if (err.code !== 'EEXIST') throw err;}
    }
    await cached(s,m.sha256);
    return change(s, st => {
        eligible(st);
        return {...st, previous:st.head || s.base, head:m.sha256, maximum:m.sequence};
    });
}
function create(vscode, context, root) {
    const profile = process.env.MESHLIT_NATIVE_PROFILE || path.join(os.homedir(),'.meshlit','native-studio');
    const session = () => settings(root,profile);
    async function open() {
        const s = await session(), st = await state(s);
        const choices = [s.policy.inbox ? 'Check private patch inbox' : 'Check official releases'];
        if (s.policy.inbox) choices.push('Read official public release notes');
        if (s.policy.publicKey && (s.policy.inbox || publicChannel(s))) choices.push(st.auto ? 'Disable automatic patch staging' : 'Enable automatic patch staging');
        if (st.head) choices.push('Roll back the Studio interface');
        if (st.hold) choices.push('Resume future Studio patches');
        const answer = await vscode.window.showQuickPick(choices,{title:'Meshlit Studio interface updates · '+s.policy.channel+(st.hold?' · rollback hold':'')});
        if (!answer) return;
        if (answer.startsWith('Read official')) {
            const notes=notesFor(await publicListing(readLimited));
            if(notes) return vscode.env.openExternal(vscode.Uri.parse(notes.url));
            return vscode.window.showInformationMessage('No official desktop VSIX release was listed.');
        }
        if (answer.startsWith('Check')) {
            const result = await check(s);
            if (result.candidate && !st.hold && await vscode.window.showInformationMessage('Install verified Studio interface '+result.candidate.m.tag+' on next launch?',{modal:true},'Stage patch') === 'Stage patch') {
                await stage(s,result.candidate,false);
                return vscode.window.showInformationMessage('Patch staged. Fully quit and reopen Meshlit Studio to activate it.');
            }
            if (!result.candidate || st.hold) {
                const note = st.hold ? 'Automatic patching is on rollback hold.' : result.reason;
                const text = note + (result.notes ? ' Official desktop release: '+result.notes.tag+'.' : (s.policy.inbox ? '' : ' No desktop VSIX release was listed.'));
                if (result.notes && await vscode.window.showInformationMessage(text,'Read release notes') === 'Read release notes')
                    await vscode.env.openExternal(vscode.Uri.parse(result.notes.url));
                else if (!result.notes) await vscode.window.showInformationMessage(text);
            }
        } else if (answer.startsWith('Roll back')) {
            if (await vscode.window.showWarningMessage('Restore the previous Studio interface on the next full launch?',{modal:true},'Roll back') === 'Roll back') {
                await rollback(s);
                await vscode.window.showInformationMessage('Rollback staged. Updates are held until you resume them.');
            }
        } else if (answer.startsWith('Resume')) await change(s,now=>({...now,hold:false}));
        else await change(s,now=>({...now,auto:answer.startsWith('Enable')}));
    }
    async function start() {
        try {
            const s = await session(), st = await state(s);
            if (!s.policy.publicKey || (!s.policy.inbox && !publicChannel(s)) || !st.auto || st.hold) return;
            const result = await check(s);
            if (result.candidate) {
                await stage(s,result.candidate,true);
                await vscode.window.showInformationMessage('A verified Meshlit Studio interface patch is ready for the next full launch.');
            }
        } catch (err) {console.warn('Studio update check:',err.message);}
    }
    return {open, start};
}
module.exports = {create, verifyExtension, settings, defaultPolicy, policy, signedManifest, check, state, change, stage, selected, rollback};
if (require.main === module) (async () => {
    const [action,root,profile] = process.argv.slice(2);
    if (!['--resolve','--rollback','--verify-bundle'].includes(action) || !root || !profile) throw Error('Invalid Studio launcher update arguments');
    const s = await settings(root,profile);
    if (action === '--verify-bundle') {
        const file=path.join(root,'meshlit-native.vsix');
        if ((await fs.stat(file)).size > limit) throw Error('Bundled Studio VSIX exceeds the size limit');
        const data=await fs.readFile(file);
        if(hash(data)!==s.base) throw Error('Bundled Studio VSIX digest mismatch');
        verifyExtension(data);
        return;
    }
    if (action === '--rollback') await rollback(s);
    process.stdout.write(await selected(s));
})().catch(err=>{console.error(err.message);process.exitCode=1;});
