// Isolated Android test origin. Only the local transport and public keys are substituted.
async function qualifyRollback(wasm) {
    await storeReady;
    const encoder = new TextEncoder();
    const encode64 = bytes => btoa(String.fromCharCode(...new Uint8Array(bytes)));
    const digest = async bytes => Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)),
        b => b.toString(16).padStart(2, '0')).join('');
    const files = new Map();
    let connected = true;
    let offlineAttempts = 0;
    window.fetch = async url => {
        if (!connected) { offlineAttempts++; throw Error('Offline'); }
        const body = files.get(new URL(url).pathname.split('/').pop());
        return new Response(body, {status: body ? 200 : 404});
    };
    signingKeys.length = 0;
    for (const sequence of [1, 2]) {
        const keys = await crypto.subtle.generateKey({name:'ECDSA',namedCurve:'P-256'}, true, ['sign','verify']);
        signingKeys.push({spki: encode64(await crypto.subtle.exportKey('spki',keys.publicKey)), first:sequence,last:sequence});
        const bytes = sequence === 1 ? wasm : new Uint8Array([...wasm,0,2,1,97]);
        const notices = encoder.encode('Qualification notices ' + sequence);
        const manifest = {format:'hyperl-portable/1',abi:1,version:'0.0.'+sequence,sequence,bytes:bytes.length,
            sha256:await digest(bytes),noticesBytes:notices.length,noticesSha256:await digest(notices)};
        const payload = encoder.encode(JSON.stringify(manifest));
        const sig = await crypto.subtle.sign({name:'ECDSA',hash:'SHA-256'},keys.privateKey,payload);
        files.set('stable.json', JSON.stringify({payload:encode64(payload),signature:encode64(sig)}));
        files.set(manifest.sha256+'.wasm',bytes);
        files.set(manifest.noticesSha256+'.txt',notices);
        await update();
    }
    connected = false;
    await rollback();
    const saved = await state();
    const receipt = await runInstalled($('program').value, $('vectors').value);
    if (saved.active.version !== '0.0.1' || saved.highest !== 2 || offlineAttempts || !receipt.includes('[0,6,12]'))
        throw Error('Offline rollback failed: ' + receipt);
    return 'passed';
}
