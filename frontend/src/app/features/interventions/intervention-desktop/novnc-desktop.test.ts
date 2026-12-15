import { expect, it, vi } from 'vitest';

const connections: FakeRfb[] = [];

class FakeRfb extends EventTarget {
  scaleViewport = false;
  resizeSession = true;
  viewOnly = true;
  background = '';
  disconnect = vi.fn();

  constructor(
    readonly screen: unknown,
    readonly url: string,
  ) {
    super();
    connections.push(this);
  }
}

vi.mock('@novnc/novnc', () => ({ default: FakeRfb }));
const { NoVncDesktop } = await import('./novnc-desktop.js');

it('disposes a connection without letting its late events affect the next one', () => {
  const screen = { replaceChildren: vi.fn() } as unknown as HTMLElement;
  const status: string[] = [];
  const events = (name: string) => ({
    connected: () => status.push(`${name}:connected`),
    ended: () => status.push(`${name}:ended`),
    unavailable: () => status.push(`${name}:unavailable`),
  });
  const first = new NoVncDesktop(screen, 'ws://local/a?ticket=one', events('a'));

  connections[0]!.dispatchEvent(new Event('connect'));
  first.dispose();
  first.dispose();
  expect(connections[0]!.disconnect).toHaveBeenCalledOnce();
  expect(screen.replaceChildren).toHaveBeenCalledOnce();
  new NoVncDesktop(screen, 'ws://local/b?ticket=two', events('b'));
  connections[0]!.dispatchEvent(new Event('disconnect'));
  connections[1]!.dispatchEvent(new Event('securityfailure'));
  expect(status).toEqual(['a:connected', 'b:unavailable']);
  expect(connections[1]!.disconnect).toHaveBeenCalledOnce();
  expect(connections.map((connection) => connection.url)).toEqual(['ws://local/a?ticket=one', 'ws://local/b?ticket=two']);
});

it('distinguishes a failed connection from a desktop that disconnected after opening', () => {
  const screen = { replaceChildren: vi.fn() } as unknown as HTMLElement;
  const events = { connected: vi.fn(), ended: vi.fn(), unavailable: vi.fn() };

  const desktop = new NoVncDesktop(screen, 'ws://local/desktop', events);

  connections.at(-1)!.dispatchEvent(new Event('disconnect'));
  expect(events.unavailable).toHaveBeenCalledOnce();
  expect(events.ended).not.toHaveBeenCalled();
  desktop.dispose();

  new NoVncDesktop(screen, 'ws://local/desktop', events);
  connections.at(-1)!.dispatchEvent(new Event('connect'));
  connections.at(-1)!.dispatchEvent(new Event('disconnect'));
  expect(events.connected).toHaveBeenCalledOnce();
  expect(events.ended).toHaveBeenCalledOnce();
  expect(events.unavailable).toHaveBeenCalledOnce();
});
