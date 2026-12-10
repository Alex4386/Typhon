// What the API sends (the core's volcano and vent objects, and config entries) and how the pages
// read it. The pages keep one flat shape per vent; this file is the only place that knows the wire.
import type { ConfigNode, LocationData, VentDetail, VentMetrics, VentRecordData, BuilderData, VolcanoDetail } from './types';

export interface WireLocation { world?: string | null; x: number; y: number; z: number }

export interface VolcanoObject {
  name: string;
  world: string;
  mode: 'dynamics' | 'guided' | 'manual';
  paused: boolean;
  alert: string;
  erupting: boolean;
  location: WireLocation;
  mainVent: string;
  vents: string[];
  datumY: number;
}

export interface VentObject {
  name: string;
  main: boolean;
  shape: string;
  origin: string;
  status?: string;
  alert: string;
  erupting: boolean;
  style: string | null;
  classifiedStyle: string | null;
  genesis: string;
  location: WireLocation;
  fissureAngle?: number;
  geometry: {
    summitY: number; baseY: number; lowestCoreY: number; averageVentHeight: number;
    craterRadius: number; calderaRadius: number; caldera: boolean;
    summitBlock?: WireLocation; lowestCoreBlock?: WireLocation;
  };
  lava: {
    flowing: boolean; currentFlowLength: number; longestFlowLength: number; moltenM3: number; frozenM3: number;
    currentNormalFlowLength?: number; longestNormalFlowLength?: number; flowsPerSecond?: number; activeBlocks?: number;
    supplyM3PerS?: number; lagSeconds?: number;
  };
  magma: { silicaWt: number; temperatureC: number; waterWt: number };
  bombs?: { exploding: boolean; maxDistance: number; perSecond: number; active: number; maxActive: number };
  ash?: { currentFlowLength: number; longestFlowLength: number };
  ejecta?: { current: number; total: number; perSecond: number };
  builder?: BuilderData;
  record?: VentRecordData;
  datumY?: number;
}

/** A setting or node as GET config returns it. */
export interface ConfigEntry {
  key: string;
  kind: 'setting' | 'volcano' | 'vent';
  type: 'number' | 'integer' | 'toggle' | 'choice' | 'auto';
  value: number | string | null;
  min: number;
  max: number;
  unit: string;
  description: string;
  choices: string[];
  source: string;
  inherited: boolean;
  pinned: boolean;
}

export interface ConfigData {
  volcano: ConfigEntry[];
  vents: Record<string, ConfigEntry[]>;
}

const loc = (l: WireLocation | undefined): LocationData => ({ world: l?.world ?? null, x: l?.x ?? 0, y: l?.y ?? 0, z: l?.z ?? 0 });

/** A volcano as the list and detail pages show it: its alert (or ERUPTING) as the status, its mode as the style line. */
export function toVolcano(o: VolcanoObject): VolcanoDetail {
  return {
    name: o.name,
    location: loc({ ...o.location, world: o.world }),
    status: o.erupting ? 'ERUPTING' : o.alert,
    style: o.mode + (o.paused ? ' (paused)' : ''),
    ventCount: o.vents.length,
    silicaWt: 0,
    vents: o.vents.map((name) => ({ name, type: '', status: o.erupting ? 'ERUPTING' : o.alert, style: '', enabled: true })),
  };
}

/** A vent object of the API as the vent pages read it. */
export function toVent(o: VentObject, datumY?: number): VentDetail & VentMetrics {
  const g = o.geometry;
  const status = o.status ?? (o.erupting ? 'ERUPTING' : o.alert);
  return {
    name: o.name,
    type: o.shape,
    status,
    style: o.classifiedStyle ?? o.style ?? '',
    enabled: true,
    location: loc(o.location),
    craterRadius: g.craterRadius,
    silicaWt: o.magma?.silicaWt ?? 50,
    fissureAngle: o.fissureAngle ?? 0,
    calderaRadius: g.calderaRadius,
    isCaldera: g.caldera,
    summitY: g.summitY,
    summitBlock: g.summitBlock ? loc(g.summitBlock) : undefined,
    baseY: g.baseY,
    lowestCoreBlock: g.lowestCoreBlock ? loc(g.lowestCoreBlock) : undefined,
    lowestCoreY: g.lowestCoreY,
    datumY: o.datumY ?? datumY ?? 63,
    averageVentHeight: g.averageVentHeight,
    bombMaxDistance: o.bombs?.maxDistance ?? 0,
    isErupting: o.erupting,
    isFlowingLava: o.lava.flowing,
    isExploding: o.bombs?.exploding ?? false,
    longestNormalLavaFlowLength: o.lava.longestNormalFlowLength ?? o.lava.longestFlowLength,
    currentNormalLavaFlowLength: o.lava.currentNormalFlowLength ?? o.lava.currentFlowLength,
    currentFlowLength: o.lava.currentFlowLength,
    longestFlowLength: o.lava.longestFlowLength,
    longestAshFlowLength: o.ash?.longestFlowLength ?? 0,
    currentAshFlowLength: o.ash?.currentFlowLength ?? 0,
    currentEjecta: o.ejecta?.current ?? 0,
    totalEjecta: o.ejecta?.total ?? 0,
    ejectaPerSecond: o.ejecta?.perSecond ?? 0,
    lavaFlowsPerSecond: o.lava.flowsPerSecond ?? 0,
    activeLavaBlocks: o.lava.activeBlocks ?? 0,
    lavaSupplyM3PerS: o.lava.supplyM3PerS ?? 0,
    lavaMoltenM3: o.lava.moltenM3,
    lavaSolidifiedM3: o.lava.frozenM3,
    lavaLagSeconds: o.lava.lagSeconds ?? 0,
    bombsPerSecond: o.bombs?.perSecond ?? 0,
    activeBombs: o.bombs?.active ?? 0,
    maxActiveBombs: o.bombs?.maxActive ?? 0,
  };
}

/** A config entry as the config fields render it. */
export function toConfigNode(e: ConfigEntry): ConfigNode {
  const type = e.type === 'integer' ? 'int' : e.type === 'toggle' ? 'boolean' : e.type === 'choice' ? 'enum' : e.type === 'auto' ? 'string' : 'double';
  let value: number | boolean | string = e.value ?? '';
  if (e.type === 'toggle') value = e.value === 'on' || e.value === 1 || e.value === '1';
  else if ((e.type === 'number' || e.type === 'integer') && typeof e.value === 'string') value = Number(e.value);
  return {
    key: e.key,
    type,
    value,
    min: e.type === 'number' || e.type === 'integer' || e.type === 'auto' ? e.min : undefined,
    max: e.type === 'number' || e.type === 'integer' || e.type === 'auto' ? e.max : undefined,
    options: e.choices.length > 0 ? e.choices : undefined,
    unit: e.unit,
    description: e.description,
    inherited: e.inherited,
  };
}
