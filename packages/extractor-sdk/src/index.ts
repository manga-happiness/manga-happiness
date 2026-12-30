export type { AcquisitionReferences } from './application/stores/acquisition-references.js';
export type { AutomaticCheck } from './application/ports/automatic-check.js';
export type { AutomaticCheckPage } from './application/ports/automatic-check-page.js';
export type { BrowserCapability } from './application/ports/browser-capability.js';
export type { BrowserPage } from './application/ports/browser-page.js';
export type { BrowserRequest } from './application/ports/browser-request.js';
export type { BrowserTask } from './application/ports/browser-task.js';
export type { Clock } from './application/ports/clock.js';
export type { HttpPolicies } from './application/ports/http-policies.js';
export type { HttpTransport } from './application/ports/http-transport.js';
export type { HttpWire } from './application/ports/http-wire.js';
export type { HttpWireRequest } from './application/models/http-wire-request.js';
export type { RecoveryCapability } from './application/ports/recovery-capability.js';
export type { SourceContext } from './application/ports/source-context.js';
export type { SourceLogger } from './application/ports/source-logger.js';
export type { Source } from './application/ports/source.js';
export type { SourceFactory } from './application/ports/source-factory.js';
export type { SourceMethods } from './application/ports/source-methods.js';
export type { UpstreamIdentity } from './domain/models/source/upstream-identity.js';
export { urlTemplateIdentity } from './domain/services/url-template-identity.js';
export { SourceCatalog } from './application/services/source-catalog.js';
export { fetchImage, imageRelay, readImageResponse } from './application/services/images.js';
export type { ImageRelay } from './application/models/image-relay.js';
export type { ImageResolver } from './application/ports/image-resolver.js';
export type { ResolvedImage } from './application/models/resolved-image.js';
export { createDefaultContext } from './composition/context.js';
export { sourceLog } from './composition/source-log.js';
export { ConsoleSourceLogger } from './infrastructure/logging/console-source-logger.js';
export { defineSource } from './composition/define-source.js';
export type { BrowserObservation } from './domain/models/browser/browser-observation.js';
export type { BrowserResponseFilter } from './domain/models/browser/browser-response-filter.js';
export type { BrowserResponseObservation } from './domain/models/browser/browser-response-observation.js';
export type { SiteCheck } from './domain/models/browser/site-check.js';
export { inspectChallenge, isChallengeInterstitial } from './domain/services/challenges.js';
export {
  BROWSER_AUTOMATION_SDK,
  compareSourceVersions,
  isNativeAddonPath,
  isSourcePackagePath,
  isSourceVersion,
  parseSourceManifest,
  parseSourcePackage,
  parseSourcePackageDeclaration,
  parseSourcePackageMetadata,
  parseSourceRepositoryIndex,
  sameSourceManifest,
  sourceOfferCompatibility,
} from './domain/services/source-contracts.js';
export { selectPackageSource } from './composition/package-sources.js';
export type { PackagedSource } from './application/ports/packaged-source.js';
export type { SourcePackageDeclaration } from './domain/models/distribution/source-package-declaration.js';
export { sourceContractSupport } from './domain/models/distribution/source-contract-support.js';
export type { ContractParseOptions } from './domain/models/distribution/contract-parse-options.js';
export type { ReceivedSourceOffer } from './domain/models/distribution/received-source-offer.js';
export type { SourceCompatibility } from './domain/models/distribution/source-compatibility.js';
export type { SourceOffer } from './domain/models/distribution/source-offer.js';
export type { SourcePackage } from './domain/models/distribution/source-package.js';
export type { SourcePackageMetadata } from './domain/models/distribution/source-package-metadata.js';
export type { SourceRepositoryIndex } from './domain/models/distribution/source-repository-index.js';
export { SourceError } from './domain/models/source/source-error.js';
export { UnsupportedCapabilityError } from './domain/models/source/unsupported-capability-error.js';
export type { SourceErrorCode } from './domain/models/source/source-error-code.js';
export type { FetchDestination } from './domain/models/http/fetch-destination.js';
export type { HttpRequest } from './domain/models/http/http-request.js';
export type { ImageResponse } from './domain/models/http/image-response.js';
export { assertJson } from './domain/services/json-values.js';
export { InvalidReferenceError } from './domain/models/catalog/invalid-reference-error.js';
export { parseChapter, serializeChapter } from './domain/services/chapter-references.js';
export type { Chapter } from './domain/models/catalog/chapter.js';
export type { LocalChapterMatch } from './domain/models/catalog/local-chapter-match.js';
export type { LocalWork } from './domain/models/catalog/local-work.js';
export type { LocalWorkMatch } from './domain/models/catalog/local-work-match.js';
export type { Manga } from './domain/models/catalog/manga.js';
export type { MangasPage } from './domain/models/catalog/mangas-page.js';
export type { MangaUpdate } from './domain/models/catalog/manga-update.js';
export type { Page } from './domain/models/catalog/page.js';
export type { SourceReference } from './domain/models/catalog/source-reference.js';
export type { UpstreamChapter } from './domain/models/catalog/upstream-chapter.js';
export type { UpstreamWork } from './domain/models/catalog/upstream-work.js';
export type { UpstreamWorkMatch } from './domain/models/catalog/upstream-work-match.js';
export type { JsonObject } from './domain/models/json/json-object.js';
export type { JsonValue } from './domain/models/json/json-value.js';
export type { SourceCapabilities } from './domain/models/source/source-capabilities.js';
export type { SourceId } from './domain/models/source/source-id.js';
export type { SourceManifest } from './domain/models/source/source-manifest.js';
export type { Choice } from './domain/models/source/choice.js';
export type { FilterDefinition } from './domain/models/source/filter-definition.js';
export type { PreferenceDefinition } from './domain/models/source/preference-definition.js';
export type { MangaUpdateInput } from './domain/models/catalog/manga-update-input.js';
export type { SearchInput } from './domain/models/catalog/search-input.js';
export type { OperationOptions } from './domain/models/source/operation-options.js';
export type { SessionCookieInput } from './domain/models/http/session-cookie-input.js';
export type { SessionIdentity } from './domain/models/http/session-identity.js';
export { DEFAULT_USER_AGENT } from './domain/services/user-agents.js';
export { resolveFilters, resolvePreferences } from './domain/services/settings.js';
export { positivePage, readSourceJson, sourceIdText } from './domain/services/source-json.js';
export { systemClock } from './infrastructure/time/system-clock.js';
export { DefaultHttpTransport } from './infrastructure/http/default-http-transport.js';
export type { HttpTransportOptions } from './infrastructure/http/http-transport-options.js';
export { ContextHttpPolicies } from './infrastructure/http/context-http-policies.js';
export { MemorySession } from './infrastructure/sessions/memory-session.js';
export type { SerializedSession } from './infrastructure/sessions/serialized-session.js';
export { RateLimitedTransport } from './infrastructure/http/rate-limited-transport.js';
export { MemoryAcquisitionReferences } from './infrastructure/cache/memory-acquisition-references.js';
export { htmlAttribute, htmlText, parseHtml, selectAll, selectFirst } from './infrastructure/html/html-documents.js';
export type { HtmlElement } from './infrastructure/html/html-element.js';
export type { HtmlNode } from './infrastructure/html/html-node.js';
