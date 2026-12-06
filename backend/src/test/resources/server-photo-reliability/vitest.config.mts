import {defineConfig} from 'vitest/config';
import {fileURLToPath} from 'node:url';
const root=fileURLToPath(new URL('../../../../../',import.meta.url));
export default defineConfig({root,resolve:{alias:{'@pinpop/shared':root+'frontend/packages/shared/src/index.ts'}},test:{environment:'node',include:['backend/src/test/resources/server-photo-reliability/*.test.ts']}});
