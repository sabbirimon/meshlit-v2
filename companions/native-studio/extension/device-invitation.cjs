// SPDX-License-Identifier: Apache-2.0
'use strict';
const crypto = require('node:crypto');
const {deviceId} = require('./device-tls.cjs');
const lifetime = 120000;
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;

function readInvitation(raw, now=Date.now()) {
    if (typeof raw !== 'string' || raw.length > 512 || !raw.startsWith('meshlit://connect?'))
        throw Error('Paste a fresh Meshlit device invitation.');
    const url = new URL(raw);
    const fields = url.searchParams;
    if (url.hash || [...fields.keys()].sort().join(',') !== 'exp,key,node,ticket,v' || fields.get('v') !== '2')
        throw Error('Invalid invitation fields.');
    const key = fields.get('key'), node = fields.get('node'), ticket = fields.get('ticket');
    const expires = Number(fields.get('exp'));
    if (!/^[0-9a-f]{182}$/.test(key) || !uuid.test(node) || !/^[0-9a-f]{32}$/.test(ticket)
        || !/^[1-9][0-9]{0,14}$/.test(fields.get('exp')) || !Number.isSafeInteger(expires))
        throw Error('Invalid device invitation.');
    const publicKey = crypto.createPublicKey({key:Buffer.from(key,'hex'), format:'der', type:'spki'});
    if (publicKey.asymmetricKeyType !== 'ec' || publicKey.asymmetricKeyDetails.namedCurve !== 'prime256v1'
        || publicKey.export({format:'der',type:'spki'}).toString('hex')!==key)
        throw Error('Unsupported invitation identity.');
    if (expires <= now || expires > now + lifetime) throw Error('Expired or invalid invitation. Check both clocks and request a fresh link.');
    return {key,node,ticket,expires,id:deviceId(key)};
}

class Invitations {
    constructor() { this.current = undefined; }
    issue(key,node,now=Date.now()) {
        const ticket = crypto.randomBytes(16).toString('hex');
        const expires = now + lifetime;
        const link = 'meshlit://connect?' + new URLSearchParams({v:'2',key,node,ticket,exp:String(expires)});
        this.current = {...readInvitation(link,now),claimed:false};
        return link;
    }
    cancel() { this.current = undefined; }
    claim(ticket,now=Date.now()) {
        const invitation = this.current;
        if (!invitation || invitation.claimed || invitation.expires<=now || invitation.ticket!==ticket)
            throw Error('Request a new single-use invitation.');
        invitation.claimed=true;
        return invitation;
    }
    consume(invitation,now=Date.now()) {
        if (!invitation || this.current!==invitation || !invitation.claimed || invitation.expires<=now)
            throw Error('Invitation expired or was cancelled before approval.');
        this.cancel();
    }
}
module.exports={Invitations,readInvitation};
