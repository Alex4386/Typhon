import { RefreshCw } from 'lucide-react';
import { useConnectionStatus } from '@/hooks/useConnectionStatus';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Card, CardAction, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card';
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';

const metres = (m: number) => `${Math.round(m).toLocaleString()} m`;

/** The session and the server's volcanoes (VolcanoService/List), in true metres. */
export default function Overview() {
  const { session, volcanoes, error, refresh } = useConnectionStatus();

  return (
    <div className="flex flex-col gap-4 p-4">
      {session && (
        <Card>
          <CardHeader>
            <CardTitle>Typhon {session.version}</CardTitle>
            <CardDescription>
              On {session.host}, as {session.invoker}. The session ends at the latest at{' '}
              {new Date(Number(session.expiresAtMs)).toLocaleString()}.
            </CardDescription>
          </CardHeader>
        </Card>
      )}

      <Card>
        <CardHeader>
          <CardTitle>Volcanoes</CardTitle>
          <CardDescription>Every volcano of the server's loaded worlds. Positions in metres; blocks for commands.</CardDescription>
          <CardAction>
            <Button variant="outline" size="sm" onClick={() => refresh()}>
              <RefreshCw /> Refresh
            </Button>
          </CardAction>
        </CardHeader>
        <CardContent>
          {error && <p className="mb-2 text-sm text-destructive">{error}</p>}
          {volcanoes.length === 0 ? (
            <p className="text-sm text-muted-foreground">No volcanoes.</p>
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Name</TableHead>
                  <TableHead>World</TableHead>
                  <TableHead>Mode</TableHead>
                  <TableHead>Alert</TableHead>
                  <TableHead>Summit</TableHead>
                  <TableHead>Main vent (block)</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {volcanoes.map((v) => (
                  <TableRow key={`${v.world}/${v.name}`}>
                    <TableCell className="font-medium">{v.name}</TableCell>
                    <TableCell>{v.world}</TableCell>
                    <TableCell>
                      {v.mode}
                      {v.paused && <Badge variant="outline" className="ml-2">paused</Badge>}
                    </TableCell>
                    <TableCell>
                      {v.alert}
                      {v.erupting && <Badge className="ml-2">erupting</Badge>}
                    </TableCell>
                    <TableCell className="tabular-nums">
                      {v.summit && `${metres(v.summit.y)} high; ${metres(v.summit.x)} E, ${metres(v.summit.z)} S`}
                    </TableCell>
                    <TableCell className="tabular-nums">
                      {v.mainVent} ({v.summitBlock?.x}, {v.summitBlock?.y}, {v.summitBlock?.z})
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>
    </div>
  );
}
