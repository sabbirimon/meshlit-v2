// Exercise the chat page and logo extracted from the packaged native Studio VSIX.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { chromium } = require('playwright');
const { execFileSync } = require('node:child_process');

async function main() {
    const [archive, browserPath, output] = process.argv.slice(2);
    const dir = fs.mkdtempSync(path.join(require('node:os').tmpdir(), 'studio-composer-'));
    try {
        execFileSync('unzip', ['-q', path.resolve(archive), 'extension/welcome.cjs', 'extension/view-help.cjs',
            'extension/system-dictation.cjs', 'extension/legacy/brand.cjs', 'extension/legacy/media/meshlit.svg', '-d', dir]);
        const { page } = require(path.join(dir, 'extension/welcome.cjs'));
        const brand = require(path.join(dir, 'extension/legacy/brand.cjs'));
        const browser = await chromium.launch({executablePath: browserPath, args:['--disable-gpu']});
        try {
            for (const [name, width, touch] of [['desktop', 1180, false], ['touch', 420, true]]) {
                const context = await browser.newContext({viewport: {width, height: 820}, hasTouch: touch});
                const tab = await context.newPage();
                const errors = [];
                tab.on('pageerror', err => errors.push(String(err)));
                await tab.addInitScript(() => {
                    window.calls = [];
                    window.acquireVsCodeApi = () => ({postMessage: msg => window.calls.push(msg)});
                });
                await tab.route('https://studio.test/', route => route.fulfill({
                    contentType:'text/html', body:page('testnonce', true, brand.markup)
                }));
                await tab.goto('https://studio.test/');
                assert(await tab.locator('#prompt').isVisible());
                assert(!(await tab.locator('#setup').isVisible()));
                assert.equal(await tab.locator('.brand svg').count(), 1);
                assert.deepEqual(await tab.evaluate(()=>calls.map(msg=>msg.op)), ['ready']);
                if (output) {
                    fs.mkdirSync(output,{recursive:true});
                    await tab.screenshot({path:path.join(output,name+'-home.png')});
                }
                await tab.locator('#prompt').fill('Keep this draft');
                await tab.locator('#setupFromChat').click();
                assert.equal(await tab.evaluate(()=>calls.at(-1).op),'openSetup');
                await tab.evaluate(()=>window.postMessage({type:'setup',visible:true,firstRun:true},'*'));
                await tab.locator('#closeSetup').click();
                assert.equal(await tab.evaluate(()=>calls.at(-1).op),'closeSetup');
                await tab.evaluate(()=>window.postMessage({type:'setup',visible:false,firstRun:true},'*'));
                assert.equal(await tab.locator('#prompt').inputValue(),'Keep this draft');
                const sandboxInput='  first line\nsecond line  '+ 'a'.repeat(66000);
                await tab.locator('#prompt').fill('/sandbox '+sandboxInput);
                await tab.locator('#send').click();
                assert.deepEqual(await tab.evaluate(()=>calls.at(-1)),{op:'sandboxTask',draft:sandboxInput});
                await tab.locator('#prompt').fill('/settings microphone');
                await tab.locator('#send').click();
                assert.deepEqual(await tab.evaluate(()=>calls.at(-1)),{op:'findSettings',query:'microphone'});
                assert(!(await tab.evaluate(()=>calls.some(msg=>msg.op==='send'))));
                await tab.locator('#addMenu').click();
                assert.equal(await tab.locator('#addPanel summary').count(),4);
                const section = tab.locator('#addPanel summary').filter({hasText:'Create and export'});
                if (touch) await section.tap(); else await section.click();
                assert(await tab.locator('#saveChat-help').isVisible());
                assert.equal(await tab.locator('#saveChat').getAttribute('aria-describedby'),'saveChat-help');
                await tab.keyboard.press('Escape');
                assert(await tab.locator('#addMenu').evaluate(el=>el===document.activeElement));
                await tab.locator('#accessMenu').click();
                await tab.locator('#accessPanel summary').filter({hasText:'Studio permissions'}).click();
                assert(await tab.locator('#accessPanel').evaluate(panel=>{
                    const box=panel.getBoundingClientRect();
                    return box.top>=0 && box.left>=0 && box.right<=innerWidth && box.bottom<=innerHeight
                      && getComputedStyle(panel).backgroundColor!=='rgba(0, 0, 0, 0)';
                }));
                assert(await tab.locator('#editAccess-help').isVisible());
                assert(!(await tab.evaluate(()=>calls.some(msg=>['permissions','ide'].includes(msg.op)))));
                if (output) {
                    fs.mkdirSync(output, {recursive:true});
                    await tab.screenshot({path:path.join(output, name+'-permissions.png')});
                }
                await tab.locator('#editAccess').click();
                assert.equal(await tab.evaluate(()=>calls.at(-1).op),'permissions');
                await tab.evaluate(()=>window.postMessage({type:'setup',visible:false,firstRun:false},'*'));
                await tab.locator('#setupFromChat').waitFor({state:'hidden'});
                assert(await tab.locator('#prompt').isVisible());
                assert.deepEqual(errors,[]);
                await context.close();
                console.log(name + ' composer, tree logo, access groups, draft and keyboard checks passed');
            }
        } finally { await browser.close(); }
    } finally { fs.rmSync(dir, {recursive:true, force:true}); }
}
main().catch(error => { console.error(error);process.exitCode=1; });
