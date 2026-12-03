// Exercise real runtime bytes with isolated, ephemeral release keys.
const assert = require('node:assert/strict');
const {createHash, generateKeyPairSync, sign} = require('node:crypto');
const fs = require('node:fs/promises');
const os = require('node:os');
const path = require('node:path');
const {pathToFileURL} = require('node:url');
const {chromium} = require('playwright');

async function test() {
    const wasm = await fs.readFile(process.argv[2]);
    const resources = path.resolve(__dirname, '../../shared-workspace/src/jvmMain/resources/hyperl-client');
    const html = await fs.readFile(path.join(resources, 'runtime.html'), 'utf8');
    const {privateKey, publicKey} = generateKeyPairSync('ec', {namedCurve:'P-256'});
    const key = publicKey.export({format:'der', type:'spki'}).toString('base64');
    const temp = await fs.mkdtemp(path.join(os.tmpdir(), 'hyperl-client-'));
    const file = path.join(temp,'runtime.html');
    const files = new Map();
    const hash = bytes => createHash('sha256').update(bytes).digest('hex');
    const successor = generateKeyPairSync('ec', {namedCurve:'P-256'});
    function release(sequence, binary, extra={}, signer=privateKey) {
        const notices = Buffer.from('Fixture notices ' + sequence);
        const m = {format:'hyperl-portable/1', abi:1, version:'1.0.'+sequence, sequence, bytes:binary.length,
            sha256:hash(binary), noticesBytes:notices.length, noticesSha256:hash(notices), ...extra};
        const payload = Buffer.from(JSON.stringify(m));
        files.set(m.sha256+'.wasm', binary);
        files.set(m.noticesSha256+'.txt', notices);
        return Buffer.from(JSON.stringify({payload:payload.toString('base64'),
            signature:sign('sha256',payload,{key:signer,dsaEncoding:'ieee-p1363'}).toString('base64')}));
    }
    const oldClient = html.replace(/const publicKey = '[^']+';/, "const publicKey = '"+key+"';");
    await fs.writeFile(file, oldClient);
    let browser;
    try {
        browser = await chromium.launch({executablePath:process.env.CHROME_BIN || undefined});
        const ctx = await browser.newContext();
        let online = true;
        let offlineRequests = 0;
        const requests = [];
        let beforeBinary;
        await ctx.route('https://raw.githubusercontent.com/sabbirimon/hyperl-releases/main/**', async route => {
            const name = new URL(route.request().url()).pathname.split('/').pop();
            requests.push(name);
            if (name.endsWith('.wasm') && beforeBinary) await beforeBinary();
            if (!online) { offlineRequests++; return route.abort(); }
            const body = files.get(new URL(route.request().url()).pathname.split('/').pop());
            await route.fulfill({status:body ? 200 : 404,body:body || '',headers:{'access-control-allow-origin':'*'}});
        });
        const page = await ctx.newPage();
        await page.goto(pathToFileURL(file).href);
        async function click(id, expected) {
            await page.locator('#'+id).click();
            await page.locator('#result').filter({hasText:expected}).waitFor({timeout:8000})
                .catch(async e => { throw Error(expected+'; displayed '+await page.locator('#result').textContent(),{cause:e}); });
        }
        await page.locator('#check:enabled').waitFor();
        assert.deepEqual(requests,[]); // Default-off opens entirely offline.
        const first = release(1,wasm);
        await click('update','No stable release');
        files.set('stable.json',first);
        requests.length = 0;
        await click('check','Signed release 1.0.1 available');
        assert.deepEqual(requests,['stable.json']);
        assert.match(await page.locator('#installed').textContent(),/No portable runtime/);
        assert.equal(await page.locator('#update').innerText(),'Install runtime');
        await click('update','Installed and verified 1.0.1');
        assert.equal(await page.locator('#update').innerText(),'Install signed update');
        assert.equal(await page.locator('#releaseFeedback > #result').count(),1);
        await click('run','[0,6,12]');
        assert.equal(await page.locator('#runFeedback > #result').count(),1);
        assert.equal(await page.locator('#rollback').isDisabled(),true);
        const secondBytes = Buffer.concat([wasm,Buffer.from([0,2,1,97])]); // Valid custom section.
        const second = release(2,secondBytes);
        files.set('stable.json',second);
        await click('update','Installed and verified 1.0.2');
        await click('update','Already up to date');
        await page.reload();
        await page.getByText('Installed 1.0.2 · Previous 1.0.1').waitFor();
        assert.equal(await page.locator('#notices').textContent(),'Fixture notices 2');
        files.set('stable.json',Buffer.from(JSON.stringify({...JSON.parse(second),signature:Buffer.alloc(64).toString('base64')})));
        await click('update','signature check failed');
        files.set('stable.json',release(3,wasm,{abi:2}));
        await click('update','Incompatible release');
        assert.match(await page.locator('#installed').textContent(),/1.0.2.*1.0.1/);
        online = false;
        await page.reload();
        assert.equal(await page.locator('#rollback').innerText(),'Restore 1.0.1');
        await click('rollback','Restored 1.0.1');
        await page.reload();
        await click('run','[0,6,12]');
        assert.equal(await page.locator('#rollback').isDisabled(),true);
        assert.equal(offlineRequests,0);
        online = true;
        files.set('stable.json',first);
        await click('update','obsolete or conflicting');
        files.set('stable.json',second);
        requests.length = 0;
        await click('automatic','1.0.2 is held after rollback');
        assert.deepEqual(requests,['stable.json']);
        assert.match(await page.locator('#installed').textContent(),/1.0.1/);
        await page.reload();
        await page.locator('#automatic:checked').waitFor();
        assert.deepEqual(requests,['stable.json']); // The six-hour cooldown survives a restart.
        await click('check','held after rollback');
        await click('update','Installed and verified 1.0.2'); // Explicitly release the hold.
        await click('automatic','Automatic updates disabled');
        files.set('stable.json',release(3,wasm));
        files.set(hash(wasm)+'.wasm',Buffer.alloc(wasm.length));
        await click('update','checksum mismatch');
        files.delete(hash(wasm)+'.wasm');
        await click('update','No stable release');
        // Simulate shipping the client trust-root update before publisher cutover.
        const nextKey = successor.publicKey.export({format:'der',type:'spki'}).toString('base64');
        const rotatedClient = oldClient.replace(/const signingKeys = .*?;/,
            'const signingKeys = '+JSON.stringify([{spki:key,first:1,last:2},
                {spki:nextKey,first:3,last:100}])+';');
        await fs.writeFile(file, rotatedClient);
        await page.reload();
        files.set('stable.json',release(3,wasm));
        await click('update','signature check failed');
        files.set('stable.json',release(3,wasm,{},successor.privateKey));
        await click('update','Installed and verified 1.0.3');
        await page.exposeFunction('recipeDone', message => { page.lastRecipe = message; });
        const recipe = async () => {
            page.lastRecipe = null;
            await page.evaluate(async () => {
                window.HyperLWorkbench = {complete: window.recipeDone};
                await runWorkbench(document.getElementById('program').value, '{"x":[-5,3,5],"w":[2,4,6]}',16777216);
            });
            await page.waitForFunction(() => document.readyState === 'complete');
            assert.match(page.lastRecipe, /\[0,12,30\]/);
            return page.lastRecipe;
        };
        assert.match(await recipe(),/1\.0\.3/);
        online = false;
        await click('rollback','Restored 1.0.2');
        assert.match(await recipe(),/1\.0\.2/);
        assert.equal(offlineRequests,0);
        // The workbench bridge shares the same store in its foreground WebView.
        online = true;
        files.set('stable.json',release(4,wasm,{},successor.privateKey));
        await click('automatic','Automatic updates enabled'); // Earlier opt-in reserved this interval.
        async function due() {
            await page.evaluate(async () => {
                const old = await state();
                await commit(old,{...old,lastAutomaticAttempt:Date.now() - autoInterval - 1});
            });
        }
        await due();
        requests.length = 0;
        assert.match(await recipe(),/1\.0\.4/);
        assert.equal(requests.length,3);
        await click('rollback','Restored 1.0.2');
        await due();
        requests.length = 0;
        assert.match(await recipe(),/1\.0\.2/);
        assert.deepEqual(requests,['stable.json']); // Same signed release stays held.
        online = false;
        await due();
        assert.match(await recipe(),/1\.0\.2/); // Offline update failure still runs the recipe.
        online = true;
        files.set('stable.json',release(5,wasm,{},successor.privateKey));
        await due();
        const other = await ctx.newPage();
        await other.goto(pathToFileURL(file).href+'#check');
        await other.locator('#result').filter({hasText:'Signed release 1.0.5 available'}).waitFor();
        let resume, started;
        const waiting = new Promise(resolve => { started = resolve; });
        beforeBinary = () => new Promise(resolve => { resume = resolve; started(); });
        await page.bringToFront();
        const overlapping = recipe();
        let timer;
        try {
            await Promise.race([waiting,new Promise((_,reject) => {
                timer = setTimeout(() => reject(Error('Automatic binary download did not start.')),15000);
            })]);
        } finally { clearTimeout(timer); }
        await other.locator('#automatic').evaluate(box => box.click()); // Another client disables promotion while bytes are in flight.
        await other.locator('#result').filter({hasText:'Automatic updates disabled'}).waitFor();
        beforeBinary = null;
        resume();
        assert.match(await overlapping,/1\.0\.2/);
        await other.close();
        assert.equal(await page.evaluate(async () => (await state()).autoUpdates),false);
        requests.length = 0;
        await page.goto(pathToFileURL(file).href+'#check');
        await page.reload();
        await page.locator('#result').filter({hasText:'Signed release 1.0.5 available'}).waitFor();
        assert.deepEqual(requests,['stable.json']);
        console.log('Passed manifest-only checks, verified install, key rotation, persistent opt-in and cooldown, foreground recipe updates, offline fallback, rollback holds, manual override and conflicting promotion rejection.');
    } finally { await browser?.close(); await fs.rm(temp,{recursive:true,force:true}); }
}
test().catch(err=>{console.error(err);process.exitCode=1;});
