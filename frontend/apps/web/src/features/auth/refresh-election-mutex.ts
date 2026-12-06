import { AuthApiFailure } from './auth-api';

const DATABASE_NAME = 'pinpop-auth-coordination-internal-v1';
const DATABASE_VERSION = 1;
const OBJECT_STORE_NAME = 'refresh-election-mutex';
const MUTEX_KEY = 'active';

export interface RefreshElectionMutex {
  run<T>(criticalSection: () => T): Promise<T>;
}

function transportFailure(): AuthApiFailure {
  return new AuthApiFailure('transport');
}

function openDatabase(factory: IDBFactory): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    let settled = false;
    let request: IDBOpenDBRequest;
    try {
      request = factory.open(DATABASE_NAME, DATABASE_VERSION);
    } catch {
      reject(transportFailure());
      return;
    }

    const rejectOnce = () => {
      if (settled) return;
      settled = true;
      reject(transportFailure());
    };

    request.onupgradeneeded = () => {
      try {
        if (!request.result.objectStoreNames.contains(OBJECT_STORE_NAME)) {
          request.result.createObjectStore(OBJECT_STORE_NAME);
        }
      } catch {
        try {
          request.transaction?.abort();
        } catch {
          // The open request's error path remains the single failure result.
        }
      }
    };
    request.onblocked = rejectOnce;
    request.onerror = rejectOnce;
    request.onsuccess = () => {
      const database = request.result;
      if (settled) {
        database.close();
        return;
      }
      settled = true;
      resolve(database);
    };
  });
}

function runSerialized<T>(database: IDBDatabase, criticalSection: () => T): Promise<T> {
  return new Promise((resolve, reject) => {
    let transaction: IDBTransaction;
    try {
      transaction = database.transaction(OBJECT_STORE_NAME, 'readwrite');
    } catch {
      reject(transportFailure());
      return;
    }

    let criticalResult: T | undefined;
    let criticalFailure: unknown;
    let criticalRan = false;
    let settled = false;

    const rejectOnce = (failure: unknown = transportFailure()) => {
      if (settled) return;
      settled = true;
      reject(failure instanceof AuthApiFailure ? failure : transportFailure());
    };

    transaction.oncomplete = () => {
      if (settled) return;
      if (!criticalRan) {
        rejectOnce();
        return;
      }
      settled = true;
      resolve(criticalResult as T);
    };
    transaction.onabort = () => rejectOnce(criticalFailure);
    transaction.onerror = () => undefined;

    let request: IDBRequest<unknown>;
    try {
      // Overlapping readwrite transactions on this empty store are serialized
      // by IndexedDB. No refresh/auth value is persisted here; localStorage
      // remains the sole canonical coordination record.
      request = transaction.objectStore(OBJECT_STORE_NAME).get(MUTEX_KEY);
    } catch {
      try {
        transaction.abort();
      } catch {
        rejectOnce();
      }
      return;
    }

    request.onerror = () => {
      criticalFailure = transportFailure();
      try {
        transaction.abort();
      } catch {
        rejectOnce(criticalFailure);
      }
    };
    request.onsuccess = () => {
      try {
        criticalResult = criticalSection();
        criticalRan = true;
      } catch (failure) {
        criticalFailure = failure;
        try {
          transaction.abort();
        } catch {
          rejectOnce(failure);
        }
      }
    };
  });
}

export function createIndexedDbRefreshElectionMutex(factory: IDBFactory): RefreshElectionMutex {
  return {
    async run<T>(criticalSection: () => T): Promise<T> {
      const database = await openDatabase(factory);
      try {
        return await runSerialized(database, criticalSection);
      } finally {
        database.close();
      }
    },
  };
}
