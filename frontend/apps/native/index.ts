import { registerRootComponent } from 'expo';

import App from './App';
import {
  configureMapTilerUserAgentIfReleaseSafe,
  createBasemapRoot,
  installMapLibreLogGuard,
} from './src/features/map';

// PP-44 R34: `registerRootComponent` returns no disposer, so the registered
// root component owns the bootstrap transform and releases it when React Native
// unmounts the tree. The factory is pure; ownership is taken in a layout effect.
const Root = createBasemapRoot(App);

// PP-44 R11: the log guard is installed first so no MapLibre request-transform
// diagnostic can reach the console, then the host-scoped User-Agent transform is
// registered for the root/process lifetime. Both run before the root component
// so the first provider request cannot precede them.
installMapLibreLogGuard();
configureMapTilerUserAgentIfReleaseSafe();

// registerRootComponent delegates the main application registration to Expo.
// It also ensures that whether you load the app in Expo Go or in a native build,
// the environment is set up appropriately
registerRootComponent(Root);
