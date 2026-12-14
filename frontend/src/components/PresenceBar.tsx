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
      <span style={{ fontSize: '12px', color: '#5f6368' }}>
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
              gap: '5px',
              padding: '2px 8px',
              borderRadius: '999px',
              fontSize: '11.5px',
              fontWeight: 600,
              backgroundColor: '#f8fafc',
              border: `1.5px solid ${user.color}`,
              color: '#1f2937',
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
