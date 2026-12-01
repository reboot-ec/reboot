import { spawnSync } from 'node:child_process';
import process from 'node:process';
import { fileURLToPath, URL } from 'node:url';

const windows = process.platform === 'win32';
const command = windows ? 'gradlew.bat' : 'sh';
const args = windows ? ['assembleDebug'] : ['./gradlew', 'assembleDebug'];
const result = spawnSync(command, args, {
  cwd: fileURLToPath(new URL('./android/', import.meta.url)),
  shell: windows,
  stdio: 'inherit',
});

if (result.error) throw result.error;
process.exitCode = result.status ?? 1;
