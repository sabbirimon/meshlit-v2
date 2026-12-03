#!/usr/bin/env node
'use strict';
const fs=require('node:fs/promises'),path=require('node:path'),http=require('node:http');
const crypto=require('node:crypto'),assert=require('node:assert/strict'),os=require('node:os');
const {execFileSync}=require('node:child_process');
const {createRequire}=require('node:module');
const playwright=createRequire(path.resolve(__dirname,'../tests/e2e/package.json'))('playwright');
const assets=new Set(['task-sandbox-core','task-sandbox-browser','task-sandbox-worker','task-sandbox-payload']);
const samples=[
    ['text-stats','মাটি 🌱\r\nlocal'],
    ['paired-scores',[{expected:'OK',baseline:'NO',candidate:'OK'},{expected:'NO',baseline:'NO',candidate:'NO'}]],
    ['numeric-stats',[21,6,15,10,8]],
];
async function main(){
    const [output,vsix]=process.argv.slice(2);
    if(!output) throw Error('Supply a new JSON receipt path.');
    const extracted=vsix ? await fs.mkdtemp(path.join(os.tmpdir(),'studio-task-package-')) : null;
    const source=extracted || path.resolve(__dirname,'../companions/native-studio/extension');
    let vsixSha256;
    if(vsix){
        execFileSync('python3',['-c',
            "import pathlib,sys,zipfile; z=zipfile.ZipFile(sys.argv[1]); dest=pathlib.Path(sys.argv[2]); "+
            "[(dest/n).write_bytes(z.read('extension/'+n)) for n in sys.argv[3:]]",
            vsix,extracted,'task-sandbox.cjs',...[...assets].map(name=>name+'.cjs')]);
        vsixSha256=crypto.createHash('sha256').update(await fs.readFile(vsix)).digest('hex');
    }
    const {runTask,limits}=require(path.join(source,'task-sandbox.cjs'));
    const guest=Buffer.from(require(path.join(source,'task-sandbox-payload.cjs')),'base64');
    const routes=[], rejected=[];
    const policy="default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; worker-src 'self'; connect-src 'none'; base-uri 'none'; frame-ancestors 'none'";
    const server=http.createServer(async(req,res)=>{
        routes.push(req.url);
        res.setHeader('Content-Security-Policy',policy);
        res.setHeader('X-Content-Type-Options','nosniff');
        if(req.url==='/'){res.setHeader('Content-Type','text/html');return res.end('<!doctype html><meta charset="utf-8"><script src="task-sandbox-core.js"></script><script src="task-sandbox-browser.js"></script>');}
        const name=/^\/(task-sandbox-[a-z]+)\.js$/.exec(req.url)?.[1];
        if(!assets.has(name)){res.statusCode=404;return res.end();}
        res.setHeader('Content-Type','application/javascript');
        res.end(await fs.readFile(path.join(source,name+'.cjs')));
    });
    await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
    let browser;
    try{
        browser=await playwright.chromium.launch({headless:true,executablePath:process.env.MESHLIT_TEST_CHROMIUM||undefined});
        const page=await browser.newPage();
        const origin='http://127.0.0.1:'+server.address().port;
        await page.route('**/*',route=>{
            if(new URL(route.request().url()).origin===origin) return route.continue();
            rejected.push(route.request().url()); return route.abort();
        });
        await page.goto(origin);
        const desktop={},web={};
        for(const [kind,input] of samples){
            const start=performance.now();
            const value=await runTask(kind,input,{timeoutMs:30000});
            desktop[kind]={value,workerAndTaskMs:Math.round((performance.now()-start)*10)/10};
            web[kind]=await page.evaluate(async({kind,input})=>{
                const start=performance.now();
                const value=await MeshlitTaskSandbox.runTask(kind,input,{timeoutMs:30000});
                return {value,workerAndTaskMs:Math.round((performance.now()-start)*10)/10};
            },{kind,input});
            assert.deepEqual(web[kind].value,value);
        }
        const browserCancellation=await page.evaluate(async()=>{
            const controller=new AbortController();
            const task=MeshlitTaskSandbox.runTask('text-stats','x'.repeat(262144),{signal:controller.signal});
            controller.abort();
            try{await task;return 'unexpected success';}catch(err){return err.name;}
        });
        assert.equal(browserCancellation,'AbortError');
        assert.deepEqual(rejected,[]);
        assert(routes.includes('/task-sandbox-worker.js') && routes.includes('/task-sandbox-payload.js'));
        const module=new WebAssembly.Module(guest), ex=new WebAssembly.Instance(module,{}).exports;
        assert.deepEqual(WebAssembly.Module.imports(module),[]);
        assert.throws(()=>ex.memory.grow(1),RangeError);
        await fs.writeFile(output,JSON.stringify({scope:'Three original inputs, one fresh worker per task. Shared import-free guest and marshal code in Node/Chromium. Times include worker startup, initialization, and return on a busy host; no throughput claim.',
            vsixSha256,node:process.version,platform:process.platform,architecture:process.arch,chromium:browser.version(),
            guestSha256:crypto.createHash('sha256').update(guest).digest('hex'),guestBytes:guest.length,
            wasmImports:WebAssembly.Module.imports(module),exportedNames:WebAssembly.Module.exports(module).map(x=>x.name),
            memoryGrowthRejected:true,limits,browserCancellation,externalRequests:rejected.length,csp:policy,
            desktop,browser:web},null,2)+'\n',{flag:'wx'});
    }finally{await browser?.close();server.closeAllConnections();await new Promise(resolve=>server.close(resolve));if(extracted) await fs.rm(extracted,{recursive:true,force:true});}
}
main().catch(err=>{console.error(err);process.exitCode=1;});
