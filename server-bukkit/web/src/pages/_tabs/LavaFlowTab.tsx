import type { ConfigNode } from '@/transport/types';
import { Flame, Mountain } from 'lucide-react';
import { LiveVent, StatCard, CollapsibleConfigSection, SilicateSlider, GasContentSlider } from './shared';

export function LavaFlowTab({ vent, configNodes, onSetConfig }: {
  vent: LiveVent;
  configNodes: ConfigNode[];
  onSetConfig: (key: string, value: string) => void;
}) {
  const flowPct = vent.longestFlowLength > 0
    ? Math.min((vent.currentFlowLength / vent.longestFlowLength) * 100, 100)
    : 0;

  const activeLavaBlocks = vent.activeLavaBlocks ?? 0;
  const moltenM3 = vent.lavaMoltenM3 ?? 0;
  const solidifiedM3 = vent.lavaSolidifiedM3 ?? 0;
  const totalM3 = moltenM3 + solidifiedM3;
  const moltenPct = totalM3 > 0 ? (moltenM3 / totalM3) * 100 : 0;
  const lagSeconds = vent.lavaLagSeconds ?? 0;
  const volume = (m3: number) => m3 >= 1e6 ? `${(m3 / 1e6).toFixed(2)}M m³` : `${Math.round(m3).toLocaleString()} m³`;

  const silicateNode = configNodes.find(n => n.key === 'lavaflow:silicateLevel');
  const gasNode = configNodes.find(n => n.key === 'lavaflow:gasContent');
  const otherNodes = configNodes.filter(n => n.key !== 'lavaflow:silicateLevel' && n.key !== 'lavaflow:gasContent');

  return (
    <div className="space-y-4">
      <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
        {/* Live rate card */}
        <div className="rounded-lg border border-border bg-card p-5 space-y-4">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-3">
              <div className={`size-10 rounded-full flex items-center justify-center ${vent.isFlowingLava ? 'bg-orange-500/20' : 'bg-muted'}`}>
                <Flame className={`size-5 ${vent.isFlowingLava ? 'text-orange-400' : 'text-muted-foreground'}`} />
              </div>
              <div>
                <div className="font-semibold">{vent.isFlowingLava ? 'Flowing' : 'Not Flowing'}</div>
                <div className="text-sm text-muted-foreground">{(vent.lavaSupplyM3PerS ?? 0).toFixed(1)} m³/s from vent</div>
              </div>
            </div>
            <div className="text-right">
              <div className="text-2xl font-bold tabular-nums">{vent.lavaFlowsPerSecond}</div>
              <div className="text-xs text-muted-foreground">blocks/s</div>
            </div>
          </div>

          {/* Farthest the lava has reached from the vent */}
          <div className="space-y-1">
            <div className="flex justify-between text-xs text-muted-foreground">
              <span>Current Flow: {vent.currentFlowLength.toFixed(1)}m</span>
              <span>Longest: {vent.longestFlowLength.toFixed(1)}m</span>
            </div>
            <div className="h-2 rounded-full bg-muted overflow-hidden">
              <div
                className={`h-full rounded-full transition-all ${vent.isFlowingLava ? 'bg-orange-500' : 'bg-muted-foreground/30'}`}
                style={{ width: `${flowPct}%` }}
              />
            </div>
          </div>

          <div className="text-xs text-muted-foreground">
            {activeLavaBlocks.toLocaleString()} molten columns
          </div>
        </div>

        {/* Lava field: where the erupted volume is */}
        <div className="rounded-lg border border-border bg-card p-5 space-y-4">
          <div className="flex items-center justify-between">
            <div className="flex items-center gap-3">
              <div className={`size-10 rounded-full flex items-center justify-center ${moltenM3 > 0 ? 'bg-orange-500/20' : 'bg-muted'}`}>
                <Mountain className={`size-5 ${moltenM3 > 0 ? 'text-orange-400' : 'text-muted-foreground'}`} />
              </div>
              <div>
                <div className="font-semibold">Lava Field</div>
                <div className="text-sm text-muted-foreground">{volume(totalM3)} erupted</div>
              </div>
            </div>
            <div className="text-right">
              <div className="text-2xl font-bold tabular-nums">{(vent.lavaSupplyM3PerS ?? 0).toFixed(1)}</div>
              <div className="text-xs text-muted-foreground">m³/s supply</div>
            </div>
          </div>

          {/* Molten vs frozen volume */}
          <div className="space-y-1">
            <div className="flex justify-between text-xs text-muted-foreground">
              <span>Molten: {volume(moltenM3)}</span>
              <span>Frozen: {volume(solidifiedM3)}</span>
            </div>
            <div className="h-2 rounded-full bg-muted overflow-hidden flex">
              {totalM3 > 0 && (<>
                <div className="h-full bg-orange-500 transition-all" style={{ width: `${moltenPct}%` }} />
                <div className="h-full bg-stone-500 transition-all" style={{ width: `${100 - moltenPct}%` }} />
              </>)}
            </div>
          </div>

          {lagSeconds > 1 && (
            <div className="text-xs text-amber-500">
              Simulation is {lagSeconds.toFixed(0)}s of physical time behind (cell budget reached)
            </div>
          )}
        </div>
      </div>

      {/* Silicate & Gas sliders */}
      <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
        {silicateNode && (
          <SilicateSlider node={silicateNode} onChange={v => onSetConfig('lavaflow:silicateLevel', v)} />
        )}
        {gasNode && (
          <GasContentSlider node={gasNode} onChange={v => onSetConfig('lavaflow:gasContent', v)} />
        )}
      </div>

      <div className="grid grid-cols-2 gap-3">
        <StatCard label="Lava Flow" value={`${vent.currentFlowLength.toFixed(1)}m`} />
        <StatCard label="Longest Flow" value={`${vent.longestFlowLength.toFixed(1)}m`} />
      </div>

      {otherNodes.length > 0 && (
        <CollapsibleConfigSection title="Lava Flow Settings" nodes={otherNodes} onSetConfig={onSetConfig} />
      )}
    </div>
  );
}
