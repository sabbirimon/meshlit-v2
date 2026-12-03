// Exercise the Android invite transport against the Studio production host and relay on loopback.
'use strict';
const {execFileSync,spawn} = require('node:child_process');
const {randomBytes} = require('node:crypto');
const {once} = require('node:events');
const fs = require('node:fs');
const {Devices} = require('../companions/native-studio/extension/device-service.cjs');
const {newIdentity} = require('../companions/native-studio/extension/pairing.cjs');
const {Relay} = require('../companions/native-studio/extension/device-relay.cjs');
const {broker} = require('../companions/studio-relay/server.cjs');

async function main() {
    const [serial,output] = process.argv.slice(2);
    if (!serial || !output) throw Error('Usage: node scripts/qualify-studio-android-pairing.cjs SERIAL RECEIPT.json');
    const adb = (...args) => execFileSync('adb',['-s',serial,...args],{encoding:'utf8',timeout:15000}).trim();
    const pkg = 'com.meshlit.v2.debug';
    const marker = 'cache/studio-invite-qualification.json';
    const identity = newIdentity(), access = randomBytes(32).toString('hex');
    const peers = new Map();
    let approvals = 0, saves = 0;
    const service = new Devices(identity,{
        peers: () => Array.from(peers.values()), accepting: () => false,
        approve: async () => { approvals++; return true; },
        save: async peer => { saves++; peers.set(peer.key,peer); },
        inventory: () => [], generate: () => { throw Error('No model access in this fixture'); }
    });
    const relay = broker(access);
    let reverse,staged=false;
    try {
        await service.start({host:'127.0.0.1',advertise:false});
        relay.server.listen(0,'127.0.0.1');
        await once(relay.server,'listening');
        const port = relay.server.address().port;
        service.relay = new Relay('http://127.0.0.1:'+port,access,identity,service.port);
        await service.relay.start();
        reverse = adb('reverse','tcp:0','tcp:'+port);
        const link = service.invitations.issue(identity.key,identity.node);
        const device = adb('shell','getprop','ro.product.model');
        execFileSync('adb',['-s',serial,'shell',
            "run-as "+pkg+" sh -c 'set -C; umask 077; cat > "+marker+"'"],{
            input:JSON.stringify({port:Number(reverse),access,link}),timeout:10000
        });
        staged=true;
        const run = spawn('adb',['-s',serial,'shell','am','instrument','-w','-e','class',
            'com.meshlit.devices.studio.StudioInviteInteropTest','-e','studioFixture','local',
            pkg+'.test/androidx.test.runner.AndroidJUnitRunner']);
        let log = '';
        run.stdout.on('data',chunk => {log+=chunk;});
        const timer=setTimeout(()=>run.kill(),150000);
        let status;
        try { [status] = await once(run,'close'); } finally {clearTimeout(timer);}
        if (status !== 0 || !log.includes('OK (1 test)') || approvals !== 1 || saves !== 1 || peers.size !== 1) {
            throw Error('Studio Android invitation qualification failed: '+log.slice(-1600));
        }
        const receipt={client:device,server:'Meshlit Studio Devices',transport:'Mutual TLS 1.3 via loopback relay and private USB ADB reverse',
            protocol:2,fixture:'Ephemeral peer identities and relay credential; simulated desktop approval',hostApprovals:approvals,
            hostPinsSaved:saves,checks:['Review parser accepts the desktop-generated link','Full SPKI and host node verified','Single-use invitation replay rejected','Known full pin reconnected and matched identity']};
        fs.writeFileSync(output,JSON.stringify(receipt,null,2)+'\n');
        console.log('Passed single-use Android invitation, replay rejection and pinned reconnect on '+device);
    } finally {
        if (staged) adb('shell','run-as',pkg,'rm','-f',marker);
        if (reverse) adb('reverse','--remove','tcp:'+reverse);
        service.stop();
        relay.stop();
    }
}
main().catch(e=>{console.error(e.message);process.exitCode=1;});
