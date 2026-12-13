import React from 'react';
import { useSheetStore } from '../store/useSheetStore';

/**
 * Displays online collaborators currently active on the open sheet.
 */
export const PresenceBar: React.FC = () => {
  const presenceUsers = useSheetStore((state) => state.presenceUsers);
  const selfId = useSheetStore((state) => state.replicaId);

  const users = Object.values(presenceUsers).sort((a, b) => {
    if (a.userId === selfId) return -1;
    if (b.userId === selfId) return 1;
    return a.userId.localeCompare(b.userId);
  });

  return (
    <div
      data-testid="presence-bar"
      style={{
        display: 'flex',
        alignItems: 'center',
        gap: '6px',
        flexWrap: 'wrap',
      }}
    >
      <span style={{ fontSize: '0.85em', color: '#555' }}>
        Online ({users.length}):
      </span>
      {users.map((user) => {
        const isSelf = user.userId === selfId;
        const shortId = user.userId.slice(0, 6);
        return (
          <span
            key={user.userId}
            data-testid={`presence-badge-${user.userId}`}
            title={isSelf ? `${user.userId} (you)` : user.userId}
            style={{
              display: 'inline-flex',
              alignItems: 'center',
              gap: '4px',
              padding: '2px 8px',
              borderRadius: '999px',
              fontSize: '0.78em',
              fontWeight: 600,
              backgroundColor: '#f5f7fa',
              border: `2px solid ${user.color}`,
              color: '#222',
            }}
          >
            <span
              style={{
                width: '8px',
                height: '8px',
                borderRadius: '50%',
                backgroundColor: user.color,
              }}
            />
            {isSelf ? `${shortId} (you)` : shortId}
          </span>
        );
      })}
    </div>
  );
};
