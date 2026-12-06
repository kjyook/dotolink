import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Image, Platform, Text, View } from 'react-native';
import {
  Camera,
  GeoJSONSource,
  Images,
  Layer,
  Map as NativeMap,
  NetworkManager,
  TransformRequestManager,
} from '@maplibre/maplibre-react-native';
import {
  createNativeV3CollisionProbe,
  recordNativeV3MissingImage,
} from './native-v3-collision-probe';
import { createNativeV3ImageRegistrationGate } from './native-v3-image-registration';
import { beginNativeV3DefaultStyleRedirect } from './native-v3-network-session';
import {
  NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY,
  NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS,
  createNativeUserApprovedThemeImages,
} from './native-user-approved-theme-assets';

// Private Debug entry only. Never import from a production entry or feature barrel.
// No env, auth, GPS or remote style is used; Metro serves repository image assets.
const CASES = ['visible/direct', 'hidden/direct', 'visible/probe', 'hidden/probe'] as const;
const CASE_DURATION_MS = 15_000;
const STYLE = {
  version: 8 as const,
  sources: {},
  layers: [
    {
      id: 'offline-background',
      type: 'background' as const,
      paint: { 'background-color': '#e5d6b7' },
    },
  ],
};
const CAMERA = { center: [127.0405, 37.54675] as [number, number], zoom: 17, bearing: 0, pitch: 0 };
const POINT: GeoJSON.FeatureCollection = {
  type: 'FeatureCollection',
  features: [
    { type: 'Feature', properties: {}, geometry: { type: 'Point', coordinates: CAMERA.center } },
  ],
};
const ASSETS = NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS.map((id) => {
  const asset = NATIVE_USER_APPROVED_THEME_ASSET_REGISTRY.find((entry) => entry.logicalId === id);
  if (!asset) throw new Error('Missing repository fixture asset');
  return asset;
});

type Observation = {
  distinctMissing: number;
  ackEvents: number;
  matchingAcks: number;
  requestedCount: number | null;
  mapLoadedSequence: number | null;
  ackSequence: number | null;
  postAckFullSequence: number | null;
  readySequence: number | null;
  strictReady: boolean;
  failed: boolean;
};

const emptyObservation = (): Observation => ({
  distinctMissing: 0,
  ackEvents: 0,
  matchingAcks: 0,
  requestedCount: null,
  mapLoadedSequence: null,
  ackSequence: null,
  postAckFullSequence: null,
  readySequence: null,
  strictReady: false,
  failed: false,
});

function OfflineCase({
  mode,
  record,
}: {
  mode: number;
  record: (mode: number, value: Observation) => void;
}) {
  const alive = useRef(true);
  const sequence = useRef(0);
  const observation = useRef(emptyObservation());
  const usesProbe = mode >= 2;
  const hidden = mode % 2 === 1;
  const [probe, setProbe] = useState(() =>
    createNativeV3CollisionProbe(
      NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS,
      NATIVE_USER_APPROVED_THEME_CARTOGRAPHY_IDS,
    ),
  );
  const currentProbe = useRef(probe);
  const images = useMemo(
    () => createNativeUserApprovedThemeImages(ASSETS, Image.resolveAssetSource),
    [],
  );
  const active = !usesProbe || probe.kind === 'passed';
  const registrationId = `pinpop-v3-registration-${mode}`;
  const [strictReady, setStrictReady] = useState(false);
  const publish = useCallback(() => {
    if (alive.current) record(mode, { ...observation.current });
  }, [mode, record]);
  const gate = useMemo(
    () =>
      createNativeV3ImageRegistrationGate({
        registrationId,
        requestedImageCount: ASSETS.length,
        isCurrent: () => alive.current,
        onReady: () => {
          observation.current.readySequence = ++sequence.current;
          observation.current.strictReady = true;
          setStrictReady(true);
          publish();
        },
        onFailure: () => {
          observation.current.failed = true;
          publish();
        },
      }),
    [registrationId, publish],
  );
  useEffect(
    () => () => {
      alive.current = false;
      gate.dispose();
    },
    [gate],
  );

  const fullyRendered = () => {
    if (!alive.current) return;
    const current = ++sequence.current;
    if (
      observation.current.ackSequence !== null &&
      observation.current.postAckFullSequence === null
    ) {
      observation.current.postAckFullSequence = current;
      publish();
    }
    gate.onMapFullyRendered();
  };

  return (
    <View style={{ flex: 1 }}>
      <View style={{ flex: 1, opacity: hidden && !strictReady ? 0 : 1 }}>
        <NativeMap
          mapStyle={STYLE}
          style={{ flex: 1 }}
          attribution={false}
          logo={false}
          compass={false}
          onDidFinishLoadingMap={() => {
            if (!alive.current) return;
            observation.current.mapLoadedSequence ??= ++sequence.current;
            publish();
            gate.onMapLoaded();
          }}
          onDidFinishRenderingFrameFully={fullyRendered}
          onDidFinishRenderingMapFully={fullyRendered}
          onDidFailLoadingMap={() => {
            if (!alive.current) return;
            observation.current.failed = true;
            publish();
          }}
        >
          <Camera initialViewState={CAMERA} />
          <Images
            key={active ? 'active' : 'probe'}
            images={active ? images : {}}
            registrationId={active ? registrationId : undefined}
            onImageRegistration={({ nativeEvent }) => {
              if (!alive.current) return;
              const current = ++sequence.current;
              observation.current.ackEvents += 1;
              observation.current.requestedCount = Number.isSafeInteger(
                nativeEvent.requestedImageCount,
              )
                ? nativeEvent.requestedImageCount
                : null;
              if (
                nativeEvent.registrationId === registrationId &&
                nativeEvent.status === 'ready' &&
                nativeEvent.requestedImageCount === ASSETS.length
              ) {
                observation.current.matchingAcks += 1;
                observation.current.ackSequence ??= current;
              }
              publish();
              gate.onNativeRegistration(nativeEvent);
            }}
            onImageMissing={({ nativeEvent }) => {
              if (!alive.current || !usesProbe || active) return;
              const next = recordNativeV3MissingImage(currentProbe.current, nativeEvent.image);
              if (next === currentProbe.current) return;
              currentProbe.current = next;
              observation.current.distinctMissing =
                next.kind === 'passed'
                  ? ASSETS.length
                  : next.kind === 'probing'
                    ? next.confirmedMissingIds.length
                    : 0;
              setProbe(next);
              publish();
            }}
          />
          <GeoJSONSource id="offline-probe-point" data={POINT}>
            {ASSETS.map((asset, index) => (
              <Layer
                key={asset.logicalId}
                id={`offline-probe-${index}`}
                type="symbol"
                layout={{
                  'icon-image': asset.logicalId,
                  'icon-allow-overlap': true,
                  'icon-ignore-placement': true,
                  'icon-size': 0.001,
                }}
                paint={{ 'icon-opacity': 0.001 }}
              />
            ))}
          </GeoJSONSource>
        </NativeMap>
      </View>
      {hidden && !strictReady ? (
        <View
          style={{
            position: 'absolute',
            top: 0,
            bottom: 0,
            left: 0,
            right: 0,
            backgroundColor: '#eee',
          }}
        />
      ) : null}
    </View>
  );
}

/** Run in a dedicated emulator through a private Debug entry, never the product root. */
export default function NativeV3MissingImageDeliveryFixture() {
  const [setup, setSetup] = useState<'pending' | 'ready' | 'rejected'>('pending');
  const [mode, setMode] = useState(0);
  const [results, setResults] = useState(() => CASES.map(emptyObservation));
  const currentMode = useRef(mode);
  currentMode.current = mode;
  useEffect(() => {
    if (!__DEV__ || Platform.OS !== 'android') {
      setSetup('rejected');
      return;
    }
    try {
      NetworkManager.setConnected(false);
      const redirect = beginNativeV3DefaultStyleRedirect(TransformRequestManager);
      if (redirect.kind !== 'started') {
        setSetup('rejected');
        return;
      }
      setSetup('ready');
      return () => redirect.session.release();
    } catch {
      setSetup('rejected');
    }
  }, []);
  const record = useCallback((which: number, value: Observation) => {
    if (which !== currentMode.current) return;
    setResults((rows) => rows.map((row, index) => (index === which ? value : row)));
  }, []);
  useEffect(() => {
    if (setup !== 'ready' || mode >= CASES.length) return;
    const timer = setTimeout(() => setMode((current) => current + 1), CASE_DURATION_MS);
    return () => clearTimeout(timer);
  }, [setup, mode]);
  const done = mode >= CASES.length;
  return (
    <View style={{ flex: 1, backgroundColor: '#fff', paddingTop: 40 }}>
      <Text style={{ color: '#111', fontSize: 18 }}>Offline Android image delivery</Text>
      <Text style={{ color: '#111' }}>
        {setup === 'ready' ? (done ? 'DONE' : CASES[mode]) : setup}
      </Text>
      {CASES.map((name, index) => (
        <View key={name} style={{ paddingVertical: 4 }}>
          <Text style={{ color: '#111' }}>{name}</Text>
          <Text style={{ color: '#111', fontSize: 12 }}>
            {`miss:${results[index]!.distinctMissing} ack:${results[index]!.matchingAcks}/${results[index]!.ackEvents} count:${results[index]!.requestedCount} ready:${results[index]!.strictReady} failed:${results[index]!.failed}`}
          </Text>
        </View>
      ))}
      {setup === 'ready' && !done ? <OfflineCase key={mode} mode={mode} record={record} /> : null}
      {done ? (
        <Text testID="offline-image-delivery-result" style={{ color: '#111', fontSize: 10 }}>
          {`OFFLINE_IMAGE_DELIVERY ${JSON.stringify({ done, cases: CASES.map((name, index) => ({ name, ...results[index]! })) })}`}
        </Text>
      ) : null}
    </View>
  );
}
