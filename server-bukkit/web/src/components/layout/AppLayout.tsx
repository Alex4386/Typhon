import { Outlet } from 'react-router-dom';
import { AppSidebar } from '@/components/app-sidebar';
import {
  SidebarInset,
  SidebarProvider,
  SidebarTrigger,
} from '@/components/ui/sidebar';
import { Separator } from '@/components/ui/separator';
import { useConnectionStatus } from '@/hooks/useConnectionStatus';

/** The host the session is on, and how long it may stay open. */
function SessionIndicator() {
  const { session } = useConnectionStatus();
  if (!session) return null;
  return (
    <div className="flex items-center gap-3 text-xs text-muted-foreground tabular-nums">
      <span>{session.host}</span>
      <span>until {new Date(Number(session.expiresAtMs)).toLocaleTimeString()}</span>
    </div>
  );
}

export default function AppLayout() {
  return (
    <SidebarProvider>
      <AppSidebar />
      <SidebarInset>
        <header className="flex h-12 shrink-0 items-center gap-2 border-b border-border px-4">
          <SidebarTrigger className="-ml-1" />
          <Separator orientation="vertical" className="mr-2 !h-4" />
          <span className="text-sm text-muted-foreground">Typhon</span>
          <div className="ml-auto">
            <SessionIndicator />
          </div>
        </header>
        <Outlet />
      </SidebarInset>
    </SidebarProvider>
  );
}
