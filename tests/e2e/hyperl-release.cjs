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
    function release(sequence, binary, extra={}) {
        const notices = Buffer.from('Fixture notices ' + sequence);
        const m = {format:'hyperl-portable/1', abi:1, version:'1.0.'+sequence, sequence, bytes:binary.length,
            sha256:hash(binary), noticesBytes:notices.length, noticesSha256:hash(notices), ...extra};
        const payload = Buffer.from(JSON.stringify(m));
        files.set(m.sha256+'.wasm', binary);
        files.set(m.noticesSha256+'.txt', notices);
        return Buffer.from(JSON.stringify({payload:payload.toString('base64'),
            signature:sign('sha256',payload,{key:privateKey,dsaEncoding:'ieee-p1363'}).toString('base64')}));
    }
    await fs.writeFile(file, html.replace(/const publicKey = '[^']+';/, "const publicKey = '"+key+"';"));
    let browser;
    try {
        browser = await chromium.launch({executablePath:process.env.CHROME_BIN || undefined});
        const ctx = await browser.newContext();
        let online = true;
        let offlineRequests = 0;
        await ctx.route('https://raw.githubusercontent.com/sabbirimon/hyperl-releases/main/**', async route => {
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
        const first = release(1,wasm);
        await click('update','No stable release');
        files.set('stable.json',first);
        await click('update','Installed and verified 1.0.1');
        await click('run','[0,6,12]');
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
        files.set('stable.json',release(3,wasm));
        files.set(hash(wasm)+'.wasm',Buffer.alloc(wasm.length));
        await click('update','checksum mismatch');
        files.delete(hash(wasm)+'.wasm');
        await click('update','No stable release');
        assert.match(await page.locator('#installed').textContent(),/1.0.2.*1.0.1/);
        online = false;
        await page.reload();
        await click('rollback','Restored 1.0.1');
        await page.reload();
        await click('run','[0,6,12]');
        assert.equal(await page.locator('#rollback').isDisabled(),true);
        assert.equal(offlineRequests,0);
        online = true;
        files.set('stable.json',first);
        await click('update','obsolete or conflicting');
        files.set('stable.json',second);
        await click('update','Installed and verified 1.0.2');
        console.log('Passed install, update, persistence, tamper and compatibility rejection, offline rollback, replay protection and re-update.');
    } finally { await browser?.close(); await fs.rm(temp,{recursive:true,force:true}); }
}
test().catch(err=>{console.error(err);process.exitCode=1;});
