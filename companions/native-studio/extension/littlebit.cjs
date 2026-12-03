'use strict';
const path=require('node:path');
const {execFile}=require('node:child_process');
const profiles = {
    compact: {objective: 'accuracy', ranks: '64,128,160', target: 0.15, bpw: 1.5},
    quality: {objective: 'accuracy', ranks: '128,192', target: 0.10, bpw: 4},
};
function tuningPolicy(cfg) {
    const preset = cfg.get('tuningPreset', 'custom');
    if (preset === 'custom') return {
        target: cfg.get('maxRelativeError', 0.2), bpw: cfg.get('maxBitsPerWeight', 1.5),
        ranks: cfg.get('ranks', '8,32,64,128'), objective: cfg.get('objective', 'latency'),
    };
    if (!Object.hasOwn(profiles, preset)) throw Error('Unknown tuning preset');
    return profiles[preset];
}
function execute(python,args,input,signal,timeout=120000){
    return new Promise((resolve,reject)=>{
        const child=execFile(python,['-I','-m',...args],{cwd:path.dirname(python),timeout,
            maxBuffer:4*1024*1024,signal},(err,stdout,stderr)=>{
            if(err)reject(Error(stderr.trim().split('\n').at(-1)||err.message));
            else { try { resolve(JSON.parse(stdout)); } catch(error) { reject(error); } }
        });
        child.stdin.on('error',()=>{});
        child.stdin.end(input);
    });
}
async function run(vscode,convert,tune=false){
    const cfg=vscode.workspace.getConfiguration('meshlit.littleBit');
    const enabled=cfg.inspect('enabled')?.globalValue===true;
    const python=cfg.inspect('python')?.globalValue||'';
    if(!enabled||!path.isAbsolute(python)){
        await vscode.commands.executeCommand('workbench.action.openSettings','meshlit.littleBit');
        return;
    }
    const budget=cfg.inspect('memoryMiB')?.globalValue??64;
    if(!Number.isInteger(budget)||budget<1||budget>512)throw Error('Select a budget between 1 and 512 MiB');
    const pick=await vscode.window.showOpenDialog({canSelectFiles:convert,canSelectFolders:!convert,canSelectMany:false,
        openLabel:convert?'Select dense SafeTensors file':'Select packed checkpoint directory'});
    if(!pick?.length)return;
    const layer=await vscode.window.showInputBox({title:'Layer name in checkpoint',ignoreFocusOut:true});
    if(!layer)return;
    if(!/^[a-zA-Z0-9_.-]{1,200}$/.test(layer))throw Error('Invalid layer name');
    let args,input='';
    if(convert){
        const out=await vscode.window.showSaveDialog({saveLabel:'Create new projection directory'});
        if(!out)return;
        if(tune){
            const choose=async label=>(await vscode.window.showOpenDialog({canSelectFiles:true,canSelectFolders:false,
                canSelectMany:false,openLabel:label}))?.[0]?.fsPath;
            const calibration=await choose('Select calibration activation rows (JSON)');
            if(!calibration)return;
            const validation=await choose('Select separate validation activation rows (JSON)');
            if(!validation)return;
            if(calibration===validation)throw Error('Choose distinct calibration and validation files');
            const {target,bpw,ranks,objective}=tuningPolicy(cfg);
            args=['hyperl.littlebit_tune',pick[0].fsPath,out.fsPath,layer,'--calibration',calibration,
                '--validation',validation,'--objective',objective,'--ranks',ranks,'--target-error',String(target),'--max-bpw',String(bpw)];
            const auditChoice=await vscode.window.showQuickPick(['Check a third held-out set','Use the validation set only'],
                {title:'Final quality check'});
            if(!auditChoice)return;
            if(auditChoice.startsWith('Check')){
                const audit=await choose('Select held-out audit activation rows (JSON)');
                if(!audit)return;
                args.push('--audit',audit);
            }
        }else{
            const rank=await vscode.window.showInputBox({title:'Factor rank',value:'8'});
            if(!rank)return;
            if(!/^\d+$/.test(rank)||Number(rank)<1||Number(rank)>65536)throw Error('Invalid factor rank');
            const mode=await vscode.window.showQuickPick(['One factor pair','Include residual factor pair'],{title:'CPU conversion'});
            if(!mode)return;
            args=['hyperl.littlebit_convert',pick[0].fsPath,out.fsPath,layer,'--rank',rank];
            if(mode.startsWith('Include'))args.push('--residual');
            if(cfg.inspect('initialization')?.globalValue==='LittleBit-2')args.push('--itq-iterations','20');
        }
    }else{
        input=await vscode.window.showInputBox({title:'Input vector or CPU batch as a JSON array',ignoreFocusOut:true});
        if(!input)return;
        const row=JSON.parse(input);
        const vector=v=>Array.isArray(v)&&v.length>0&&v.length<=65536&&v.every(Number.isFinite);
        const batch=Array.isArray(row)&&Array.isArray(row[0]);
        if(batch ? !row.every(v=>vector(v)&&v.length===row[0].length) : !vector(row))throw Error('Expected a finite vector or a rectangular batch');
        args=['hyperl.littlebit',pick[0].fsPath,layer];
        const route=cfg.inspect('route')?.globalValue||'CPU';
        if(batch){
            if(route!=='CPU')throw Error('Use the CPU route to run a batch');
            args.push('--batch');
        }
        if(!['CPU','CPU + Metal','Android CPU + Metal'].includes(route))throw Error('Unknown projection route');
        if(route!=='CPU'){
            const bridge=cfg.inspect('metalBridge')?.globalValue||'', device=cfg.inspect('metalDevice')?.globalValue||'';
            if(!path.isAbsolute(bridge)||!device)throw Error('Select the Metal bridge and GPU in LittleBit settings');
            args.push('--metal-bridge',bridge,'--metal-device',device);
        }
        if(route==='Android CPU + Metal'){
            const worker=cfg.inspect('androidWorker')?.globalValue||'', serial=cfg.inspect('adbSerial')?.globalValue||'';
            if(!path.isAbsolute(worker)||!serial)throw Error('Select the Android worker and ADB serial in LittleBit settings');
            args.push('--android-worker',worker,'--adb-serial',serial);
        }
    }
    args.push('--budget-mib',String(budget));
    const result=await vscode.window.withProgress({location:vscode.ProgressLocation.Notification,
        cancellable:true,title:'HyperL LittleBit'},async(_,token)=>{
        const stop=new AbortController();
        const sub=token.onCancellationRequested(()=>stop.abort());
        try{return await execute(python,args,input,stop.signal,tune?900000:120000);}finally{sub.dispose();}
    });
    const doc=await vscode.workspace.openTextDocument({language:'json',content:JSON.stringify(result,null,2)});
    await vscode.window.showTextDocument(doc);
}
module.exports={run,execute};
