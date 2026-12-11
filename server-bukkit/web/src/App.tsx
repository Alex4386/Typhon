import { HashRouter, Navigate, Route, Routes } from 'react-router-dom';
import { TooltipProvider } from '@/components/ui/tooltip';
import { ConnectionProvider, useConnectionStatus } from '@/hooks/useConnectionStatus';
import AppLayout from '@/components/layout/AppLayout';
import Overview from './pages/Overview';
import Connect from './pages/Connect';

/** The app's pages need an open session: without one they go to the connect page. */
function Connected() {
  const { online } = useConnectionStatus();
  return online ? <AppLayout /> : <Navigate to="/connect" replace />;
}

export default function App() {
  return (
    <TooltipProvider>
      <HashRouter>
        <ConnectionProvider>
          <Routes>
            <Route path="/connect" element={<Connect />} />
            <Route element={<Connected />}>
              <Route path="/" element={<Overview />} />
            </Route>
          </Routes>
        </ConnectionProvider>
      </HashRouter>
    </TooltipProvider>
  );
}
