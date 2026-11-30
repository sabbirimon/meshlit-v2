// Copyright 2026 Sabbir Hassan Imon. See private client terms in runtime.html.
const fs = require('node:fs/promises');
const path = require('node:path');
const { randomUUID } = require('node:crypto');

module.exports = async function openHyperL(vscode, context) {
    const dir = context.globalStorageUri.fsPath;
    await fs.mkdir(dir, {recursive:true});
    const manager = path.join(dir, 'hyperl-runtime.html');
    const temp = path.join(dir, randomUUID() + '.tmp');
    try {
        await fs.copyFile(path.join(context.extensionPath, 'hyperl-runtime.html'), temp);
        await fs.rename(temp, manager);
    } finally { await fs.rm(temp, {force:true}); }
    if (!await vscode.env.openExternal(vscode.Uri.file(manager))) throw Error('Unable to open the HyperL runtime manager.');
};
