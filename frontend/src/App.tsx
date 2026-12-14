import React, { useState, useEffect } from 'react';
import { useSheetStore } from './store/useSheetStore';
import { HandRolledGrid } from './components/HandRolledGrid';
import { ReactWindowGrid } from './components/ReactWindowGrid';
import { HistoryPanel } from './components/HistoryPanel';
import { PresenceBar } from './components/PresenceBar';
import { Toolbar } from './components/Toolbar';
import { FormulaBar } from './components/FormulaBar';
import { PRESENCE_SWEEP_MS } from './api/presence';
import { stompClient } from './api/stompClient';
import './App.css';

function App() {
  const seedGrid = useSheetStore(state => state.seedGrid);
  const setSheetContext = useSheetStore(state => state.setSheetContext);
  const applyRemoteOp = useSheetStore(state => state.applyRemoteOp);
  const handleOpError = useSheetStore(state => state.handleOpError);
  const applyCatchUpOps = useSheetStore(state => state.applyCatchUpOps);
  const applyPresenceEvent = useSheetStore(state => state.applyPresenceEvent);
  const pruneExpiredPresence = useSheetStore(state => state.pruneExpiredPresence);
  const clearPresence = useSheetStore(state => state.clearPresence);
  const rows = useSheetStore(state => state.rows);
  const error = useSheetStore(state => state.error);
  const [useReactWindow, setUseReactWindow] = useState(false);

  useEffect(() => {
    if (import.meta.env.DEV) {
      const controller = new AbortController();
      let cancelled = false;
      const sweepTimer = window.setInterval(() => {
        pruneExpiredPresence();
      }, PRESENCE_SWEEP_MS);
      const handleBeforeUnload = () => {
        stompClient.disconnect();
      };
      window.addEventListener('beforeunload', handleBeforeUnload);

      // Auto-connect STOMP for development
      fetch('/api/auth/dev-token', { method: 'POST', signal: controller.signal })
        .then(res => res.json())
        .then(data => {
          if (cancelled) return;
          const { token, sheetId, userId } = data;
          setSheetContext(sheetId, userId);
          stompClient.connect(
            sheetId,
            token,
            applyRemoteOp,
            handleOpError,
            applyCatchUpOps,
            undefined,
            applyPresenceEvent
          );
        })
        .catch(err => {
          if (cancelled || err?.name === 'AbortError') return;
          console.error('Failed to init dev session', err);
        });
      
      return () => {
        cancelled = true;
        controller.abort();
        window.clearInterval(sweepTimer);
        window.removeEventListener('beforeunload', handleBeforeUnload);
        clearPresence();
        stompClient.disconnect();
      };
    }
  }, []);

  const handleSeed = () => {
    seedGrid(10000, 26); // 10k rows, 26 cols
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', height: '100vh', width: '100%', boxSizing: 'border-box', position: 'relative' }}>
      <header style={{ padding: '7px 14px', background: '#ffffff', color: '#1f2937', borderBottom: '1px solid #e1e3e6', flexShrink: 0, display: 'flex', alignItems: 'center', gap: '12px' }}>
        <h1 style={{ margin: 0, fontSize: '15px', fontWeight: 600, letterSpacing: '-0.01em', color: '#111827' }}>GridSync</h1>
        
        {import.meta.env.DEV && (
          <div
            data-testid="dev-tools-bar"
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: '8px',
              padding: '2px 8px',
              borderRadius: '6px',
              border: '1px dashed #cbd5e1',
              background: '#f8fafc',
              fontSize: '12px',
            }}
          >
            <span style={{ fontWeight: 700, color: '#1a73e8', fontSize: '11px' }}>DEV TOOLS</span>
            <button onClick={handleSeed} style={{ padding: '3px 8px', background: '#1a73e8', color: 'white', border: 'none', borderRadius: '4px', cursor: 'pointer', fontSize: '11.5px', fontWeight: 500 }}>
              [DEV] Seed 10k Rows
            </button>
            <label style={{ display: 'flex', alignItems: 'center', gap: '4px', cursor: 'pointer', fontSize: '11.5px' }}>
              <input
                type="checkbox"
                checked={useReactWindow}
                onChange={(e) => setUseReactWindow(e.target.checked)}
              />
              [DEV] Use react-window
            </label>
          </div>
        )}

        <PresenceBar />
        
        {error && (
          <span style={{ color: 'red', fontWeight: 'bold' }}>
            Error: {error}
          </span>
        )}
      </header>

      <Toolbar />
      <FormulaBar />
      
      <main style={{ flexGrow: 1, overflow: 'hidden', position: 'relative' }}>
        <HistoryPanel />
        {import.meta.env.DEV ? (
          <React.Profiler id="GridProfiler" onRender={(_id, phase, actualDuration) => {
            console.log(`[PROFILER] ${useReactWindow ? 'ReactWindow' : 'HandRolled'} ${phase} duration: ${actualDuration.toFixed(2)}ms`);
          }}>
            {rows.length === 0 ? (
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
                <p>No data. Click [DEV] Seed 10k Rows to generate.</p>
              </div>
            ) : (
              useReactWindow ? <ReactWindowGrid /> : <HandRolledGrid />
            )}
          </React.Profiler>
        ) : (
          rows.length === 0 ? (
            <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
              <p>No sheet data loaded.</p>
            </div>
          ) : (
            useReactWindow ? <ReactWindowGrid /> : <HandRolledGrid />
          )
        )}
      </main>
    </div>
  );
}

export default App;
