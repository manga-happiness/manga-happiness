import { CookieJar } from 'tough-cookie';
import type { SerializedSession } from './serialized-session.js';
import type { SessionCookieInput } from '../../domain/models/http/session-cookie-input.js';
import type { SessionIdentity } from '../../domain/models/http/session-identity.js';
import { SourceError } from '../../domain/models/source/source-error.js';
import { DEFAULT_USER_AGENT } from '../../domain/services/user-agents.js';

export class MemorySession {
  private cookieJar: CookieJar;
  generation = 1;
  revision = 0;
  private currentIdentity: SessionIdentity;

  constructor(
    identity: SessionIdentity = { userAgent: DEFAULT_USER_AGENT, policy: 'fixed' },
    restored?: SerializedSession,
  ) {
    const selected = restored?.identity ?? identity;

    this.validateIdentity(selected);
    this.currentIdentity = structuredClone(selected);

    if (
      restored &&
      (restored.version !== 1 ||
        !Number.isSafeInteger(restored.generation) ||
        restored.generation < 1 ||
        !Number.isSafeInteger(restored.revision) ||
        restored.revision < 0)
    ) {
      throw new SourceError('INVALID_RESPONSE', 'Invalid stored session version or counters');
    }

    this.cookieJar = restored ? CookieJar.deserializeSync(restored.cookies) : new CookieJar();
    this.generation = restored?.generation ?? 1;
    this.revision = restored?.revision ?? 0;
  }

  private validateIdentity(identity: SessionIdentity): void {
    if (!identity.userAgent?.trim() || !['fixed', 'allow-joint-update'].includes(identity.policy)) {
 throw new SourceError(
        'IDENTITY_CONFLICT',
        'Valid User-Agent and identity policy are required',
      ); 
}

    if (identity.proxy && !['http:', 'https:'].includes(new URL(identity.proxy).protocol)) {
 throw new SourceError('IDENTITY_CONFLICT', 'Proxy must use HTTP or HTTPS'); 
}
  }

  get jar(): CookieJar {
    return this.cookieJar;
  }

  get identity(): SessionIdentity {
    return structuredClone(this.currentIdentity);
  }

  cookieHeader(url: string): string {
    return this.cookieJar.getCookieStringSync(url);
  }

  protected async changed(): Promise<void> {}

  serialize(): SerializedSession {
    const cookies = this.cookieJar.serializeSync();

    if (!cookies) {
 throw new SourceError('INVALID_RESPONSE', 'Session store did not provide a cookie snapshot'); 
}

    return {
      version: 1,
      identity: this.identity,
      generation: this.generation,
      revision: this.revision,
      cookies,
    };
  }

  async mergeCookies(url: string, cookies: string[], generation: number): Promise<boolean> {
    if (generation !== this.generation) {
 return false; 
}

    for (const cookie of cookies) {
 this.cookieJar.setCookieSync(cookie, url, { ignoreError: true }); 
}

    if (cookies.length) {
      this.revision++;
      await this.changed();
    }

    return true;
  }

  private configuredJar(
    identity: SessionIdentity,
    cookies: SessionCookieInput[],
    preserveCookies: boolean,
  ): CookieJar {
    this.validateIdentity(identity);
    const jar = preserveCookies
      ? CookieJar.deserializeSync(this.serialize().cookies)
      : new CookieJar();

    for (const entry of cookies) {
      const url = new URL(entry.url);

      if (!['http:', 'https:'].includes(url.protocol)) {
 throw new SourceError('IDENTITY_CONFLICT', 'Cookie scope must be HTTP or HTTPS'); 
}

      jar.setCookieSync(entry.cookie, url.href);
    }

    return jar;
  }

  validateConfiguration(
    identity: SessionIdentity,
    cookies: SessionCookieInput[],
    preserveCookies: boolean,
  ): void {
    this.configuredJar(identity, cookies, preserveCookies);
  }

  /** Validate the whole authorized update before changing the live identity or jar. */
  async installConfiguration(
    identity: SessionIdentity,
    cookies: SessionCookieInput[],
    options: { preserveCookies: boolean; advanceGeneration: boolean },
  ): Promise<void> {
    const jar = this.configuredJar(identity, cookies, options.preserveCookies);

    this.cookieJar = jar;
    this.currentIdentity = structuredClone(identity);

    if (options.advanceGeneration) {
      this.generation++;
      this.revision = 0;
    }

    if (cookies.length || (!options.preserveCookies && !options.advanceGeneration)) {
 this.revision++; 
}

    await this.changed();
  }

  async updateIdentity(identity: SessionIdentity): Promise<void> {
    await this.installConfiguration(identity, [], {
      preserveCookies: false,
      advanceGeneration: true,
    });
  }
}
