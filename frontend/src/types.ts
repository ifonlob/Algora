export type Scheme = 'GENERIC' | 'COUNT' | 'SENTINEL' | 'SENTINEL_MULTI' | 'EOF' | 'SINGLE';
export type Language = 'JAVA' | 'C' | 'CPP';
export type Work = 'NEW' | 'ACTIVE' | 'PARKED' | 'REVIEW';
export type Origin = 'PUBLIC' | 'PERSONAL' | 'VALIDATED' | 'PROPOSED';
export type Verdict = 'AC' | 'WA' | 'PE' | 'CE' | 'RTE' | 'TLE' | 'MLE' | 'RF' | 'OTRO';

export interface Classification {
  level: number;
  concepts: string[];
  prerequisites: string[];
  reason: string;
  confidence: 'BAJA' | 'MEDIA' | 'ALTA';
  summary?: string;
  input?: string;
  output?: string;
}

export interface Problem {
  id: number;
  title: string;
  volume: number;
  url: string;
  state: 'DISCOVERED' | 'IMPORTED' | 'SAMPLES';
  starter: boolean;
  hasSample: boolean;
  concepts: string[];
  classification: Classification | null;
  classificationSource: string | null;
  provisional: boolean;
  needsReview: boolean;
  scheme: Scheme;
  favorite: boolean;
  work: Work;
  reviewDue: boolean;
  stats: { ac?: number; totalSubs?: number; dacu?: number; totalUsers?: number; observedAt: string } | null;
}

export interface Coverage {
  discovered: number;
  imported: number;
  withSamples: number;
  indexed: number;
  withConcepts: number;
  classified: number;
  reviewed: number;
  volumes: number[];
  concepts: string[];
  levels: number[];
}

export interface CatalogPage { items: Problem[]; page: number; more: boolean }
export interface ImportJob {
  id: string;
  mode: 'STARTER' | 'CATALOG' | 'PROBLEM' | 'VOLUME' | 'BATCH';
  target: number | null;
  state: 'QUEUED' | 'RUNNING' | 'DONE' | 'PARTIAL' | 'FAILED';
  processed: number;
  errors: string[];
}
export interface Draft { version: string | null; code: string | null; updatedAt: string | null; language: Language }
export interface Study {
  version: string | null;
  work: Work;
  favorite: boolean;
  notes: string;
  personalLevel: number | null;
  reviewAt: string | null;
  inputScheme: Scheme | null;
  classification: Classification | null;
  privateStatement: string;
}
export interface TestCase {
  id: string;
  origin: Origin;
  name: string;
  stdin: string;
  expected: string | null;
  sourceVersion: string | null;
  validation: string | null;
  validatedFor: string | null;
  createdAt: string;
}
export interface ProblemDetail {
  problem: Problem;
  source: { author?: string; title: string; limits: string; sampleUrl?: string; sampleHash?: string; categories?: string[] } | null;
  reading: { summary: string; input: string; output: string } | null;
  topicSource: { categories: { id: number; name: string }[]; observedAt: string; ruleVersion: string } | null;
  sourceVersion: string | null;
  checkedAt: string | null;
  drafts: Record<Language, Draft>;
  study: Study;
  tests: TestCase[];
}
export interface Revision {
  id: string;
  code: string | null;
  name: string;
  kind: 'MANUAL' | 'RUN' | 'RESTORE' | 'TUTOR';
  restoredFrom: string | null;
  createdAt: string;
  language: Language;
}
export interface Official {
  id: string;
  revisionId: string;
  verdict: Verdict;
  date: string;
  reference: string;
  provenance: 'DECLARADO';
  declaredAt?: string | null;
  clientOperationId?: string | null;
  sessionId?: string | null;
  correctsId?: string | null;
}
/** Texto de compatibilidad con el juez derivado del perfil realmente usado en esa ejecución. */
export function profileCompatibility(compiler: string): string {
  if (compiler.includes('1.7 reales')) return 'Compatible con el juez oficial (JDK 7 real)';
  if (compiler.includes('--release 7')) return 'Aproximada: sintaxis/API/bytecode 7 sobre JVM moderna';
  return 'Aproximada: estándar fijado; la versión oficial del juez no está publicada';
}
export interface RunnerProfile {
  engine: string;
  compiler: string;
  file: string;
  memoryMib: number;
  compileSeconds: number;
  wallSeconds: number;
  outputBytes: number;
  tasks: number;
  cpu: string;
}
export interface JudgePollScope {
  stopped: boolean;
  httpStatus: number | null;
  blockedUntil: string | null;
  reason: string | null;
}
export interface JudgeStatus {
  manual: boolean;
  lookup: boolean;
  assist: boolean;
  receipt: boolean;
  verdictObserve?: boolean;
  autoSubmit?: boolean;
  backgroundTab?: boolean;
  reviewRatingSupported: boolean;
  reason: string | null;
  pollScope?: JudgePollScope | null;
}
export interface JudgeBridgeStatus {
  pendingChallengeId?: string | null;
  enabled: boolean;
  paired: boolean;
  manuallyRevoked?: boolean;
  verdictObserve?: boolean;
  autoSubmit?: boolean;
  backgroundTab?: boolean;
  extensionId: string | null;
  expiresAt: string | null;
  idleExpiresAt: string | null;
  instanceId: string | null;
  allowedExtensionIds: string[];
}
export type DesktopBrowserTier = 'CERTIFIED' | 'COMPATIBLE' | 'EXPERIMENTAL' | 'UNSUPPORTED';
export type DesktopBrowserFamily = 'CHROMIUM' | 'GECKO';
export interface DesktopBrowserInfo {
  id: string;
  label: string;
  family: DesktopBrowserFamily;
  tier: DesktopBrowserTier;
  available: boolean;
  executable: string | null;
  isDefault: boolean;
  supportsExtension: boolean;
  extensionsPage: string;
  storeUrl: string;
  installNote: string;
}
export interface DesktopBrowserCatalog {
  browsers: DesktopBrowserInfo[];
  selectedBrowserId: string | null;
  selectedExecutable: string | null;
  selectedMissing: boolean;
  defaultBrowserId: string | null;
  wizardCompleted: boolean;
  wizardSkipped: boolean;
  updatedAt: string | null;
}
export interface SelectBrowserResult {
  catalog: DesktopBrowserCatalog;
  revokedPreviousSession: boolean;
}
export interface JudgePairingIssued {
  challengeId?: string;
  code: string;
  port: number;
  instanceId: string;
  judgeEpoch: number;
  expiresAt: string;
}
export interface JudgeProfile {
  configured: boolean;
  judge: string;
  accountId: string | null;
  epoch: number;
  lookupEnabled: boolean;
  updatedAt: string | null;
}
export type JudgeIntentState =
  | 'PREPARED'
  | 'CLAIMED'
  | 'OBSERVED'
  | 'CANDIDATE'
  | 'RECONCILE'
  | 'POLLING'
  | 'DECLARED'
  | 'CANCELED'
  | 'EXPIRED'
  | 'FAILED';
export interface JudgeIntent {
  id: string;
  generation: string;
  judge: string;
  problemId: number;
  revisionId: string;
  language: Language;
  codeSha256: string;
  codeBytes: number;
  sessionId: string | null;
  clientOperationId: string;
  channel: 'D_PLUS' | 'BRIDGE';
  expectedAccount: string | null;
  state: JudgeIntentState;
  version: number;
  preparedAt: string;
  expiresAt: string;
  claimedAt: string | null;
  observedRemoteId: string | null;
  observedChange: 'UNKNOWN' | 'CHANGED' | 'UNCHANGED' | string;
  observedPhase: string | null;
  pollCount: number;
  nextPollAt: string | null;
  pollStartedAt: string | null;
  pollExpiresAt: string | null;
  remoteEvidence: 'NONE' | 'OBSERVED_ID' | 'WS_CONTRASTED' | string;
  remoteVerdictRaw: string | null;
  remoteVerdict: Verdict | null;
  remoteExecutionMs: number | null;
  remoteMemoryKib: number | null;
  remoteRanking: number | null;
  remoteSubmittedAt: string | null;
  remoteErrorCode: string | null;
  remoteErrorMessage: string | null;
  confirmOperationId: string | null;
  confirmBaseVersion: number | null;
  officialResultId: string | null;
  closedSessionId: string | null;
  closeReason: string | null;
  updatedAt: string;
  sendUrl: string;
}
export interface JudgeLink {
  officialResultId: string;
  judge: string;
  remoteId: string;
  accountId: string | null;
  problemId: number;
  revisionId: string;
  language: Language;
  channel: 'D_PLUS' | 'BRIDGE' | string;
  remoteEvidence: 'OBSERVED_ID' | 'WS_CONTRASTED' | string;
  binding: 'DECLARADO';
  verdictRaw: string | null;
  verdict: Verdict | null;
  executionMs: number | null;
  memoryKib: number | null;
  ranking: number | null;
  remoteSubmittedAt: string | null;
  observedAt: string;
  importedHistory: boolean;
}
export interface JudgeConfirmResult {
  official: Official;
  judgeLink: JudgeLink | null;
  closedSessionId: string | null;
  closeReason: string | null;
}
export interface Services {
  runner: { available: boolean; profiles: Partial<Record<Language, RunnerProfile>>; message: string | null };
  ai: {
    configured: boolean; provider: string; model: string; destination: string | null; local: boolean;
    version: string; temporary: boolean; serverDestination: string | null;
  };
  judge?: JudgeStatus;
}
export type RunState = 'QUEUED' | 'COMPILING' | 'RUNNING' | 'DONE' | 'FAILED' | 'CANCELING' | 'CANCELED';
export type Outcome = 'MATCH' | 'DIFFERENT' | 'OBSERVED' | 'COMPILE_ERROR' | 'RUNTIME_ERROR' | 'TIME_LIMIT'
  | 'MEMORY_LIMIT' | 'OUTPUT_LIMIT' | 'SERVICE_ERROR' | 'INVALID_OUTPUT';
export interface Run {
  id: string;
  problemId: number;
  revisionId: string;
  sourceVersion: string | null;
  state: RunState;
  comparator: string;
  profile: RunnerProfile | null;
  failure: string | null;
  createdAt: string;
  finishedAt: string | null;
  language: Language;
}
export interface Difference {
  line: number;
  column: number;
  expectedLine: string;
  actualLine: string;
  expectedChar: string | null;
  actualChar: string | null;
}
export interface Attempt {
  test: TestCase;
  attemptId: string;
  result: {
    outcome: Outcome;
    engine: { stdout: string; stderr: string; phase: string; wallMs?: number; peakKiB?: number; exitCode?: number };
    difference: Difference | null;
  } | null;
}
export interface RunDetail { run: Run; cases: Attempt[] }
export interface Preferences {
  goal: string;
  minutes: number;
  concepts: string[];
  intervals: number[];
  allowAi: boolean;
  dismissed: string[];
  recommender?: string;
}
export interface Workspace { generation: string; preferencesVersion: string; preferences: Preferences; skills: string[] }
export type ReviewRating = 'AGAIN' | 'HARD' | 'GOOD' | 'EASY';
export interface Session {
  id: string;
  pausedAt?: string | null;
  problemId: number;
  goal: string;
  minutes: number;
  review: boolean;
  reflection: string | null;
  autonomous: boolean | null;
  startedAt: string;
  finishedAt: string | null;
  revisionId: string | null;
  reviewRating?: ReviewRating | null;
}
export interface Evidence { runId: string; problemId: number; revisionId: string; at: string }
export interface Skill { name: string; level: string; practiced: number[]; autonomous: number[]; reviewed: number[] }
export interface Observation {
  category: string;
  label: string;
  frequency: number;
  confidence: string;
  attempts: Evidence[];
}
export interface Challenge { id: number; title: string }
export interface Suggestion { kind: string; problemId: number | null; title: string | null; reason: string; evidence: Evidence[];
  family?: string; policyVersion?: string; reasonCodes?: string[]; concept?: string | null; factors?: string[] }
export interface HybridComparison {
  policyVersion: string;
  computedAt: string;
  families: {
    family: 'REVIEW' | 'REINFORCE' | 'NEXT';
    v2Suggestion: Suggestion | null;
    totalCandidates: number;
    truncated: boolean;
    hybrid: {
      problemId: number;
      title: string;
      score: number | null;
      factors: { name: string; value: number | null; present: boolean }[];
    }[];
  }[];
}
export interface Dashboard {
  resume: Challenge | null;
  reviews: Challenge[];
  suggestions: Suggestion[];
  skills: Skill[];
  observations: Observation[];
  active: Session | null;
  week: { executions: number; hints: number; reflections: number; reviews: number; corrections: number };
  recommenderPolicy?: string;
  fallbackFamilies?: string[];
  coldStart?: boolean;
  decisionId?: string | null;
}
export type TutorAction = 'HINT' | 'ERROR' | 'REVIEW' | 'EDGE' | 'COMPARE' | 'NEXT' | 'SOLUTION';
export interface TutorReview {
  id: string;
  problemId: number;
  revisionId: string;
  runId: string | null;
  action: TutorAction;
  level: number;
  provider: string;
  model: string;
  promptVersion: string;
  state: 'QUEUED' | 'RUNNING' | 'DONE' | 'FAILED' | 'CANCELED';
  answer: { observation: string; hypothesis: string; nextStep: string; proposedCode: string | null } | null;
  failure: string | null;
  createdAt: string;
}
