'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');
const {performance} = require('node:perf_hooks');
const vscode = require('vscode');

const sha = file => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const read = file => JSON.parse(fs.readFileSync(file, 'utf8'));
const layer = 'model.layers.0.self_attn.k_proj';

exports.run = async function () {
    const fixture = process.env.MESHLIT_TEST_FIXTURE;
    const work = process.env.MESHLIT_TEST_WORK;
    const ext = vscode.extensions.getExtension('meshlit.native-studio');
    assert(ext, 'Missing installed Meshlit Studio VSIX');
    await ext.activate();
    const commands = await vscode.commands.getCommands(true);
    for (const name of ['Tune','Convert','Project']) assert(commands.includes('meshlit.studio.littleBit' + name));
    const files = Object.fromEntries(['studio.cjs','littlebit.cjs','package.json'].map(name =>
        [name, sha(path.join(ext.extensionPath, name))]));
    // Replace only operator selections. The installed command and its process runner, editor settings,
    // real document display, and command registry execute in the actual editor extension host.
    const handler = require(path.join(ext.extensionPath, 'littlebit.cjs'));
    const original = handler.run;
    let answers;
    handler.run = (api, ...args) => {
        const take = key => {
            assert(answers.has(key), 'Unexpected interaction: ' + key);
            const value = answers.get(key);
            answers.delete(key);
            return value;
        };
        const dialogs = {
            showOpenDialog: opts => [vscode.Uri.file(take(opts.openLabel))],
            showSaveDialog: opts => vscode.Uri.file(take(opts.saveLabel)),
            showInputBox: opts => take(opts.title),
            showQuickPick: (items, opts) => {
                const choice = take(opts.title);
                assert(items.includes(choice));
                return choice;
            },
        };
        const window = new Proxy({}, {get: (_, key) => dialogs[key] ?? api.window[key]});
        return original(new Proxy({}, {get: (_, key) => key === 'window' ? window : api[key]}), ...args);
    };
    const cfg = vscode.workspace.getConfiguration('meshlit.littleBit');
    const dense = path.join(fixture, 'selected.safetensors');
    const auditFile = path.join(fixture, 'audit.json');
    const timed = {};
    async function invoke(name, responses, label) {
        answers = new Map(Object.entries({'Layer name in checkpoint': layer, ...responses}));
        const previous = vscode.window.activeTextEditor?.document;
        const start = performance.now();
        await vscode.commands.executeCommand('meshlit.studio.littleBit' + name);
        timed[label] = Math.round(performance.now() - start);
        assert.equal(answers.size, 0, 'Unused answers: ' + [...answers.keys()]);
        const doc = vscode.window.activeTextEditor?.document;
        assert(doc && doc !== previous && doc.languageId === 'json', 'Command did not display a new JSON receipt');
        return JSON.parse(doc.getText());
    }
    try {
        const converted = await invoke('Convert', {'Select dense SafeTensors file': dense,
            'Create new projection directory': path.join(work, 'converted'), 'Factor rank': '8',
            'CPU conversion': 'One factor pair'}, 'convertRank8');
        assert.equal(converted.rank, 8);
        assert.equal(converted.itqIterations, 20);
        const presets = {};
        for (const [preset, limit, bits] of [['compact',0.15,1.5],['quality',0.10,4]]) {
            await cfg.update('tuningPreset', preset, vscode.ConfigurationTarget.Global);
            const out = path.join(work, preset);
            const result = await invoke('Tune', {'Select dense SafeTensors file': dense,
                'Create new projection directory': out, 'Select calibration activation rows (JSON)': path.join(fixture, 'calibration.json'),
                'Select separate validation activation rows (JSON)': path.join(fixture, 'selection.json'),
                'Final quality check': 'Check a third held-out set', 'Select held-out audit activation rows (JSON)': auditFile},
                'tune' + preset);
            assert.equal(result.decision, 'selected_packed');
            assert.equal(result.objective, 'accuracy');
            assert.equal(result.maxTensorBitsPerWeight, bits);
            assert.equal(result.targetRelativeError, limit);
            assert(result.audit.relativeOutputError <= limit && result.selected.tensorBitsPerWeight <= bits);
            presets[preset] = {candidate: result.selected.candidate, tensorBitsPerWeight: result.selected.tensorBitsPerWeight,
                auditRelativeError: result.audit.relativeOutputError, baselineAuditRelativeError: result.baselineAudit.relativeOutputError,
                fitRows: result.calibrationRows, selectionRows: result.selectionRows, auditRows: result.auditRows,
                checkpointSha256: sha(path.join(out, 'model.safetensors'))};
        }
        const rows = read(auditFile).slice(0, 2);
        const responses = values => ({'Select packed checkpoint directory': path.join(work, 'quality'),
            'Input vector or CPU batch as a JSON array': JSON.stringify(values)});
        const batch = await invoke('Project', responses(rows), 'projectBatch');
        let peak = 0;
        for (const [i, row] of rows.entries()) {
            const scalar = await invoke('Project', responses(row), 'projectRow' + i);
            assert.equal(scalar.length, 192);
            assert.equal(batch[i].length, scalar.length);
            for (let j = 0; j < scalar.length; j++) peak = Math.max(peak, Math.abs(batch[i][j] - scalar[j]));
        }
        assert.equal(batch.length, rows.length);
        assert(peak < 0.001, 'CPU batch and single-row outputs differ: ' + peak);
        fs.writeFileSync(path.join(work, 'receipt.tmp'), JSON.stringify({editor: vscode.version,
            extension: ext.id, version: ext.packageJSON.version, installedCommandFiles: files,
            scope: 'Fresh local VSIX installed in an isolated editor profile. Scripted file pickers, quick picks and input boxes. Actual palette handlers, editor documents, persisted settings and isolated HyperL subprocesses. CPU route only. Command times include starting Python and opening the JSON result.',
            model: read(path.join(fixture, 'provenance.json')), layer, route: 'CPU',
            budgetMiB: cfg.get('memoryMiB'), converted, presets, batch: {rows: batch.length, width: batch[0].length,
                maxAbsoluteDifferenceFromSingleRows: peak}, commandMilliseconds: timed}));
        fs.renameSync(path.join(work, 'receipt.tmp'), path.join(work, 'receipt.json'));
    } finally {
        handler.run = original;
    }
};
