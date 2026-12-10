import { useEffect, useMemo, useState, useCallback, useRef } from 'react';
import { useParams, Link } from 'react-router-dom';
import type { ConfigNode, BuilderData } from '@/transport/types';
import { toConfigNode, toVent, type ConfigData, type VentObject } from '@/transport/wire';
import { getApi } from '@/transport/api';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { TabsContent } from '@/components/ui/tabs';
import { WrappedTabsList } from '@/components/wrapped-tab-list';
import SmartTabs from '@/components/smart-tabs';
import IconTabsTrigger from '@/components/icon-tabs-trigger';
import { ArrowLeft, Flame, Bomb, Info, Settings, Zap, ChevronsUpDown, Play, Square, HardHat, ClipboardList } from 'lucide-react';
import { VolcanoCrossSectionRaw } from '@/components/volcano/VolcanoCrossSection';
import { Collapsible, CollapsibleTrigger, CollapsibleContent } from '@/components/ui/collapsible';
import { useSettings } from '@/hooks/useSettings';
import { VolcanoIcon } from '@/components/icons/VolcanoIcon';
import { OverviewTab, EruptionTab, LavaFlowTab, BombsTab, BuilderTab, OtherConfigTab, RecordTab, STATUS_COLORS } from './_tabs';

const METRICS_POLL_INTERVAL = 2000;

export default function VentDetail() {
  const { name, ventName } = useParams<{ name: string; ventName: string }>();
  const [wire, setWire] = useState<VentObject | null>(null);
  const [config, setConfig] = useState<ConfigNode[]>([]);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const settings = useSettings();
  const metricsTimer = useRef<ReturnType<typeof setInterval>>(undefined);
  const base = name && ventName ? `/volcanoes/${encodeURIComponent(name)}/vents/${encodeURIComponent(ventName)}` : '';

  // one object holds the vent: geometry, lava, bombs, ejecta, builder and record
  const fetchVent = useCallback(() => {
    if (!base) return;
    getApi().get<VentObject>(base).then(res => {
      if (res.status === 200 && res.data) setWire(res.data);
      else setError('Vent not found');
    }).catch(e => setError((e as Error).message));
  }, [base]);

  const readConfig = useCallback((data: ConfigData | undefined) => {
    if (data && ventName && data.vents?.[ventName]) setConfig(data.vents[ventName].map(toConfigNode));
  }, [ventName]);

  const fetchConfig = useCallback(() => {
    if (!base) return;
    getApi().get<ConfigData>(`${base}/config`).then(res => {
      if (res.status === 200) readConfig(res.data);
    }).catch(() => {});
  }, [base, readConfig]);

  /** Runs a line of the command tree and shows what it answered. */
  const command = useCallback(async (args: string[]) => {
    const res = await getApi().post<{ ok: boolean; lines: string[] }>('/commands/run', { root: 'volcano', args });
    setNotice(res.data?.lines?.join(' ') ?? '');
    fetchVent();
  }, [fetchVent]);

  const configureBuilder = useCallback(async (data: Partial<BuilderData & { args: Record<string, string> }>) => {
    if (!name || !ventName) return;
    const y = data.args?.y_threshold ?? wire?.builder?.args?.y_threshold;
    if (data.enabled === false || data.type === null || y == null) await command([name, 'vent', ventName, 'build', 'off']);
    else await command([name, 'vent', ventName, 'build', 'height', String(Math.round(Number(y)))]);
  }, [name, ventName, wire, command]);

  const ventAction = useCallback(async (action: 'start' | 'stop') => {
    if (!name || !ventName) return;
    const res = await getApi().post<{ ok: boolean; lines: string[] }>(`/volcanoes/${encodeURIComponent(name)}/${action}`, { vent: ventName });
    setNotice(res.data?.lines?.join(' ') ?? '');
    fetchVent();
  }, [name, ventName, fetchVent]);

  // Initial load
  useEffect(() => { fetchVent(); fetchConfig(); }, [fetchVent, fetchConfig]);

  // Poll the vent object (geometry changes during eruptions)
  useEffect(() => {
    metricsTimer.current = setInterval(fetchVent, METRICS_POLL_INTERVAL);
    return () => clearInterval(metricsTimer.current);
  }, [fetchVent]);

  const live = useMemo(() => (wire ? toVent(wire) : null), [wire]);
  const vent = live;
  const builder = wire?.builder ?? null;
  const record = wire?.record ?? null;

  const setConfigNode = useCallback(async (key: string, value: string) => {
    if (!base) return;
    const res = await getApi().patch<ConfigData & { lines?: string[] }>(`${base}/config`, { [key]: value });
    if (res.status === 200) {
      readConfig(res.data);
      setNotice('');
      if (key === 'eruption.style') fetchVent();
    } else {
      setNotice(res.data?.lines?.join(' ') ?? 'Not set');
    }
  }, [base, readConfig, fetchVent]);

  const configGroups = useMemo(() => {
    const groups: Record<string, ConfigNode[]> = {};
    for (const node of config) {
      const prefix = node.key.split('.')[0];
      if (!groups[prefix]) groups[prefix] = [];
      groups[prefix].push(node);
    }
    return groups;
  }, [config]);

  const blueMapBaseUrl = settings?.blueMap?.publicUrl ?? null;

  return (
    <div className="p-6 space-y-6">
      <div>
        <Link to={`/volcanoes/${encodeURIComponent(name!)}`}>
          <Button variant="ghost" size="sm" className="gap-1 -ml-2 mb-2 text-muted-foreground">
            <ArrowLeft className="size-4" /> {name}
          </Button>
        </Link>

        {error ? (
          <div className="rounded-lg border border-destructive bg-destructive/10 p-4 text-sm text-destructive">
            {error}
          </div>
        ) : !vent ? (
          <p className="text-muted-foreground">Loading...</p>
        ) : (
          <>
            <div className="flex items-center gap-3 mb-1">
              <h1 className="text-2xl font-bold">{vent.name}</h1>
              <Badge variant="secondary" className="gap-1">
                <span className={`inline-block size-2 rounded-full ${STATUS_COLORS[vent.status] || 'bg-gray-400'}`} />
                {vent.status.replace(/_/g, ' ')}
              </Badge>
              {wire?.genesis && <Badge variant="outline" title={wire.genesis}>{wire.genesis.split(':')[0]}</Badge>}
              <div className="flex items-center gap-1 ml-auto">
                {live?.isErupting ? (
                  <Button variant="destructive" size="sm" className="gap-1.5" onClick={() => ventAction('stop')}>
                    <Square className="size-3.5" /> Stop
                  </Button>
                ) : (
                  <Button variant="default" size="sm" className="gap-1.5" onClick={() => ventAction('start')}>
                    <Play className="size-3.5" /> Erupt
                  </Button>
                )}
              </div>
            </div>
            <p className="text-sm text-muted-foreground">{vent.type} &middot; {wire?.style ? `asked ${wire.style.toLowerCase()}, ` : ''}{vent.style ? `observed ${vent.style.toLowerCase()}` : 'not erupting'}</p>
            {notice && <p className="text-sm text-muted-foreground mt-1">{notice}</p>}
          </>
        )}
      </div>

      {live && (
        <>
          {live.summitBlock != null && (
            <Collapsible defaultOpen>
              <div className="rounded-lg border border-border bg-card">
                <CollapsibleTrigger className="flex w-full items-center justify-between p-4 text-sm font-medium hover:bg-muted/50 transition-colors rounded-lg">
                  <div className="flex items-center gap-2">
                    <VolcanoIcon className="size-4" />
                    Cross Section — {live.name}
                  </div>
                  <ChevronsUpDown className="size-4 text-muted-foreground" />
                </CollapsibleTrigger>
                <CollapsibleContent>
                  <div className="px-4 pb-4">
                    <VolcanoCrossSectionRaw vent={live} />
                  </div>
                </CollapsibleContent>
              </div>
            </Collapsible>
          )}

          <SmartTabs defaultValue="overview">
            <WrappedTabsList>
              <IconTabsTrigger value="overview" icon={Info}>Overview</IconTabsTrigger>
              <IconTabsTrigger value="eruption" icon={Zap}>Eruption</IconTabsTrigger>
              <IconTabsTrigger value="lavaflow" icon={Flame}>Lava Flow</IconTabsTrigger>
              <IconTabsTrigger value="bombs" icon={Bomb}>Bombs</IconTabsTrigger>
              <IconTabsTrigger value="record" icon={ClipboardList}>Record</IconTabsTrigger>
              <IconTabsTrigger value="builder" icon={HardHat}>Builder</IconTabsTrigger>
              <IconTabsTrigger value="config" icon={Settings}>Config</IconTabsTrigger>
            </WrappedTabsList>

            <TabsContent value="overview">
              <OverviewTab vent={live} blueMapBaseUrl={blueMapBaseUrl} />
            </TabsContent>

            <TabsContent value="eruption">
              <EruptionTab vent={live} configNodes={configGroups['eruption'] || []} ventGeometryNodes={configGroups['vent'] || []} onSetConfig={setConfigNode} />
            </TabsContent>

            <TabsContent value="lavaflow">
              <LavaFlowTab vent={live} configNodes={[...(configGroups['magma'] || []), ...(configGroups['lava'] || [])]} onSetConfig={setConfigNode} />
            </TabsContent>

            <TabsContent value="bombs">
              <BombsTab vent={live} configNodes={[...(configGroups['bombs'] || []), ...(configGroups['explosion'] || [])]} onSetConfig={setConfigNode} />
            </TabsContent>

            <TabsContent value="record">
              <RecordTab record={record} />
            </TabsContent>

            <TabsContent value="builder">
              <BuilderTab vent={live} builder={builder} onConfigure={configureBuilder} />
            </TabsContent>

            <TabsContent value="config">
              <OtherConfigTab
                groups={configGroups}
                onSetConfig={setConfigNode}
              />
            </TabsContent>
          </SmartTabs>
        </>
      )}
    </div>
  );
}
