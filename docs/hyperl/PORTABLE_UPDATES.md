# Portable HyperL updates in Meshlit

Open **HyperL runtime** from Meshlit. On a fresh profile, opening the manager reads local storage. **Check for updates** retrieves the signed stable manifest and reports the available version. You can also open the manager with the `#check` fragment. A check records the highest verified release sequence and downloads only the manifest.

Choose **Install runtime** or **Install signed update** to download the portable WebAssembly CPU runtime and its notices. Meshlit verifies the publisher signature, ABI, artifact sizes and SHA-256 digests, then executes a known-answer test before promoting the candidate. A successful update retains the current working version for one offline rollback. The runtime applies to portable vector recipes. Native Android worker updates follow the installed APK.

**Install signed updates automatically** is off by default. Enabling it permits an initial installation and future refreshes in that local client profile. A due check runs when the visible manager opens or regains focus after being hidden, while it remains visible, or before an Android foreground Workbench portable recipe. The check reserves a six-hour interval before contacting the channel, including on failure. A manual check is available immediately. If an automatic download fails, the running recipe can still use an already installed, verified runtime. Desktop Studio opens the manager in the selected browser. A closed browser or inactive WebView has no background updater.

**Restore** verifies and activates the retained version using local bytes. The restored version stays active when the channel advertises the release you rolled back. A newer signed release can update automatically. **Install signed update** explicitly reinstalls the held release. A failed download or competing change leaves the winning active and previous versions intact. The stable manifest, binary and notices are the only channel requests. Each browser or Android WebView profile maintains its own consent and history.

The regression fixture uses a temporary browser profile, ephemeral publisher keys and locally intercepted channel responses. Pass the compiled HyperL portable module to the test.

```sh
CHROME_BIN="/path/to/chrome" node tests/e2e/hyperl-release.cjs /path/to/runtime.wasm
```
