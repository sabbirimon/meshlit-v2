import { hapTasks } from '@ohos/hvigor-ohos-plugin';
import { copyFileSync, mkdirSync } from 'node:fs';
import { resolve } from 'node:path';

const raw = resolve(__dirname, 'src/main/resources/rawfile');
mkdirSync(raw, { recursive: true });
copyFileSync(resolve(__dirname, '../../shared-workspace/src/jvmMain/resources/hyperl-client/runtime.html'),
  resolve(raw, 'hyperl-runtime.html'));

export default { system: hapTasks, plugins: [] };
