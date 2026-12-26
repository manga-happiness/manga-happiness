import { describe, expect, it } from 'vitest';
import type { RunnerUpMessage, SessionSnapshot } from '@manga-happiness/runtime-protocol';
import type { SourceBinding } from '../models/source-binding.js';
import { SessionService } from './session-service.js';

/** The session of a source that uses a solver's User-Agent and gets its pages from a solver. */
function published(solverDetails: boolean) {
  const messages: RunnerUpMessage[] = [];
  let until = 1000;
  const binding = {
    revision: 'rev-1',
    context: {
      session: {
        id: 'session-1',
        publicSnapshot: () => ({
          scope: { sourceId: 'test.source' },
          generation: 2,
          revision: 1,
          status: 'UNVALIDATED',
          ownUserAgent: false,
          userAgentOrigin: 'SOLVER',
        }),
      },
      controls: { subscribe: () => () => {}, snapshot: () => [], pageDelivery: () => ({ solver: { id: 's1', name: 'First' }, until }) },
    },
  } as unknown as SourceBinding;
  const service = new SessionService(
    { publish: (message) => messages.push(message) },
    () => {},
    () => 0,
    1000,
    solverDetails,
  );

  service.track(binding);

  return {
    refresh(value: number) {
      until = value;
      service.refresh();
    },
    sessions: () => messages.flatMap((message): SessionSnapshot[] => (message.t === 'session' ? [message.session] : [])),
  };
}

describe('published sessions', () => {
  it('tell where the User-Agent and the pages come from, again when the delivery changes', () => {
    const { refresh, sessions } = published(true);

    expect(sessions()).toMatchObject([
      { revision: 1, userAgentOrigin: 'SOLVER', pageDelivery: { solver: { id: 's1', name: 'First' }, until: 1000 } },
    ]);
    refresh(1000);
    expect(sessions()).toHaveLength(1);
    refresh(2000);
    expect(sessions().at(-1)).toMatchObject({ revision: 2, pageDelivery: { until: 2000 } });
  });

  it('leave both out for a backend that does not know them', () => {
    const [session] = published(false).sessions();

    expect(session).toBeDefined();
    expect(session).not.toHaveProperty('userAgentOrigin');
    expect(session).not.toHaveProperty('pageDelivery');
  });
});
