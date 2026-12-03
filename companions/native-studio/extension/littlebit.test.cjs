const test = require('node:test');
const assert = require('node:assert/strict');
const {run} = require('./littlebit.cjs');
test('disabled projections and tuning open settings before requesting any model',async()=>{
    let opened=0;
    const vscode={workspace:{getConfiguration:()=>({inspect:()=>({workspaceValue:true})})},
        commands:{executeCommand:async(command,filter)=>{
            assert.equal(command,'workbench.action.openSettings');
            assert.equal(filter,'meshlit.littleBit');
            opened++;
        }}};
    await run(vscode,false);
    await run(vscode,true,true);
    assert.equal(opened,2);
});
