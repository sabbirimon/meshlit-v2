# Meshlit Studio for VS Code — initial workspace handoff

Run **Meshlit: Open Workspace in Studio** from the Command Palette. Choose a trusted Meshlit executable/app when prompted. Local trusted folders only; repository settings cannot override the launcher, and no shell command is constructed from the folder path. Nothing is uploaded and no model call occurs.

This first extension opens the embedded Meshlit coding workspace. It does not yet provide a VS Code chat participant, language server, debugger, autonomous edits or shared usage-budget authority. Those need separate contracts and qualification. Existing beta.5 installers predate the workspace entry point; use the native Studio suite or point the workstation launcher at `scripts/launch-studio-dev.sh` with a suite staged in `dist/Meshlit-Studio`.

Package with `python3 scripts/package-vscode-extension.py /absolute/output.vsix`, then VS Code → Extensions → Install from VSIX. For development, start VS Code with `--extensionDevelopmentPath=/absolute/repository/companions/vscode`. `node --test companions/vscode/extension.test.cjs` checks argument boundaries. No runtime npm dependencies, telemetry, bundled VS Code code or proprietary assets.

Reference: [VS Code extension manifest](https://code.visualstudio.com/api/references/extension-manifest), [Workspace Trust](https://code.visualstudio.com/api/extension-guides/workspace-trust).
