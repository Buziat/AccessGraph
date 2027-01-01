/** Requests to the Java server. The server makes every access decision. This page only displays them. */

export type Person = { id: string; name: string };
/** The company at a glance. It names no documents. */
export type ChartPerson = {
  id: string;
  name: string;
  departments: string[];
  projects: string[];
  /** The head is the manager of that department or the lead of that project. */
  roles: { name: string; type: ScopeType; scope: string | null; head: boolean }[];
};
export type Chart = {
  name: string;
  departments: Record<string, { name: string; parent: string | null }>;
  projects: Record<string, { name: string; department: string | null }>;
  people: ChartPerson[];
  documents: number;
  policies: number;
};
export type Access = { action: string; allowed: boolean; project: string | null };
/** The request is the one this person made to read it, while nobody has answered. */
export type Doc = { id: string; name: string; type: string; sensitivity: string; access: Access[]; request: PendingRequest | null };
export type Profile = {
  name: string;
  departments: string[];
  projects: string[];
  roles: { role: string; scope: string | null }[];
  attributes: { label: string; value: unknown }[];
};
export type Outcome = 'PASSED' | 'FAILED' | 'UNKNOWN_TARGET' | 'UNKNOWN_CONDITION' | 'NOT_APPLICABLE' | 'SKIPPED' | 'WAIVED';
export type Check = { name: string; kind: 'REQUIREMENT' | 'GRANT'; outcome: Outcome };
/** One policy in a decision, with what was missing if it could not be checked. */
export type Step = Check & { missing: string[] };
export type Result = { decision: 'PERMIT' | 'DENY'; trace: Step[] };

/** Something a person holds that can lead to a document. */
export type Connection = { id: string; type: 'DEPARTMENT' | 'PROJECT' | 'ROLE' | 'EXCEPTION'; name: string };
/** One policy that leads to a document. */
export type Route = {
  action: 'discover' | 'read' | 'approve';
  policy: string;
  /** The connection it depends on, or null when it needs none. */
  via: string | null;
  /** Other connections it needs as well, by name. */
  with: string[];
  relation: string | null;
  allowed: boolean;
  /** Refused by these required rules or, when allowed, these are the ones that an exception goes past. */
  rules: Check[];
};
export type MapDocument = { id: string; name: string; type: string; sensitivity: string; access: Access[]; routes: Route[] };
export type AccessMap = {
  employee: string;
  name: string;
  connections: Connection[];
  documents: MapDocument[];
  /** How many documents this person cannot see, or null when the viewer may not know. */
  hidden: number | null;
};

export type ScopeType = 'COMPANY' | 'DEPARTMENT' | 'PROJECT';
export type RoleAssignment = { role: string; type: ScopeType; scope: string | null };
export type OwnerType = 'DEPARTMENT' | 'PROJECT' | 'EMPLOYEE';
export type PersonDetails = {
  name: string;
  roles: RoleAssignment[] | null;
  /** The roles this person may give out. */
  mayGive: string[] | null;
  /** The facts this person was chosen to record. */
  mayRecord: string[] | null;
  departments: string[] | null;
  projects: string[] | null;
  /** Only the ones that the viewer may record. */
  attributes: Record<string, unknown> | null;
};
/** Something the company records about people. The options are the choices of an enumeration. */
export type FactType = 'BOOLEAN' | 'ENUMERATION' | 'NUMBER' | 'DATE';
export type Fact = { label: string; type: FactType; options: string[] };
export type DocumentDetails = {
  name: string;
  type: string;
  sensitivity: string;
  ownerType: OwnerType;
  owner: string;
  projects: string[];
};
/** Waits for any one of the approvers, or for an administrator when there are none. It is about reading a document, getting a role or, without either, joining. */
export type PendingRequest = {
  employee: string;
  role: string | null;
  scopeType: ScopeType | null;
  scope: string | null;
  document: string | null;
  /** The required rules that approving would bypass. */
  bypassed: string[];
  text: string;
  requestedBy: string;
  approvers: string[];
  canApprove: boolean;
  /** This person can answer, although it is normally up to the approvers. */
  steppingIn: boolean;
  canTakeBack: boolean;
  /** The person can read the document by now, so there is nothing to approve. */
  needless: boolean;
  /** It is about a document that the viewer can no longer see, so who answers it is not said. */
  hidden: boolean;
};
export type Report = {
  documents: { id: string; name: string }[];
  people: {
    id: string;
    name: string;
    administrator: boolean;
    roles: string[];
    departments: string[];
    projects: string[];
    rights: string[];
    exceptions: string[];
    /** One list of actions per document, in the same order. Empty means hidden. */
    access: string[][];
  }[];
};
export type HistoryEvent = {
  at: string;
  actor: string;
  askedBy: string | null;
  steppedInFor: string[];
  kind: 'ROLE_GIVEN' | 'ROLE_TAKEN' | 'RIGHT_GIVEN' | 'RIGHT_TAKEN' | 'OTHER';
  text: string;
  person: string | null;
  role: string | null;
  scopeType: ScopeType | null;
  scope: string | null;
  inEffect: boolean;
  /** It is in effect, and this person may give out and take away that role. */
  canUndo: boolean;
};
/** The parts of the company that this person needs for administration. A part they may not use is null. */
export type Company = {
  name: string;
  departments: Record<string, { name: string; parent: string | null }>;
  projects: Record<string, { name: string; department: string | null }>;
  roles: Record<string, string>;
  people: Record<string, PersonDetails>;
  attributes: Record<string, Fact> | null;
  documents: Record<string, DocumentDetails> | null;
  documentTypes: string[];
  sensitivities: string[];
  policies: { id: string; enabled: boolean; about: 'SEE' | 'USE' | 'COMPANY'; text: PolicyText }[] | null;
  /** The documents a policy can name. */
  documentNames: Record<string, string> | null;
  /** The roles this person may give out. */
  assignableRoles: string[];
  /** The facts this person may record. */
  recordableFacts: string[];
  /** The requests this person can answer or made themselves. */
  requests: PendingRequest[];
  /** The exceptions this person can end. */
  exceptions: { employee: string; name: string; document: string; documentName: string; bypassed: string[] }[];
};
/** What a page opens with, from one moment. The profile is null for the visitor and for someone who no longer exists, the company for someone who can change nothing. */
export type Workspace = { people: Person[]; profile: Profile | null; permissions: string[]; documents: Doc[]; company: Company | null };
/** The stored logic of a policy, put into words by the server. */
export type PolicyText = { name: string; kind: 'REQUIREMENT' | 'GRANT'; applies: string; condition: string };
export type Who = {
  type: 'EVERYONE' | 'ROLE' | 'DEPARTMENT' | 'PROJECT' | 'DOCUMENT_DEPARTMENT' | 'DOCUMENT_PROJECT' | 'ATTRIBUTE';
  id?: string;
  where?: ScopeType;
  /** For a fact, the choices that count or the lowest number. */
  values?: string[];
};
export type Which = { type: 'ALL' | 'TYPE' | 'SENSITIVITY' | 'DOCUMENT'; value?: string };
export type Change =
  | { type: 'write_policy'; only: boolean; who: Who; actions: string[]; documents: Which }
  | { type: 'rename_company'; name: string }
  | { type: 'save_place'; placeType: 'DEPARTMENT' | 'PROJECT'; place: string | null; name: string; parent: string | null; head: string | null }
  | { type: 'remove_place'; placeType: 'DEPARTMENT' | 'PROJECT'; place: string }
  | { type: 'assign_role' | 'remove_role'; employee: string; role: string; scopeType: ScopeType; scope: string | null }
  | { type: 'set_giving'; employee: string; roles: string[] }
  | { type: 'enable_policy'; policy: string; enabled: boolean }
  | {
      type: 'save_person';
      person: string | null;
      name: string;
      departments: string[];
      projects: string[];
      /** Only what changes. Null clears a record. */
      attributes: Record<string, unknown>;
    }
  | { type: 'save_fact'; fact: string | null; label: string; valueType: FactType; options: string[]; recorders: string[] }
  | { type: 'remove_fact'; fact: string }
  | {
      type: 'approve' | 'decline';
      employee: string;
      role: string | null;
      scopeType: ScopeType | null;
      scope: string | null;
      document: string | null;
    }
  | { type: 'request_access'; document: string }
  | { type: 'end_exception'; employee: string; document: string }
  | { type: 'remove_person'; person: string }
  | {
      type: 'save_document';
      document: string | null;
      name: string;
      documentType: string;
      sensitivity: string;
      ownerType: OwnerType;
      owner: string;
      projects: string[];
    }
  | { type: 'remove_document'; document: string };
/** The document is null when the effect concerns administering the company. */
export type Effect = {
  employee: string;
  name: string;
  document: string | null;
  documentName: string | null;
  gained: string[];
  lost: string[];
};
/** Partial previews cover only documents that this person can see. Whatever is waiting needs approval first. */
export type Preview = {
  effects: Effect[];
  /** What an edit writes over, with the old and the new value, in the words of the history. */
  edits: string[];
  waiting: { request: string; approvers: string[] }[];
  policy: PolicyText | null;
  /** People who fit a new policy and are still refused, listed under each required rule that refuses them. */
  blocked: { policy: string; people: string[] }[];
  /** The required rules that an exception goes past, or would if this request were approved. */
  bypassed: string[];
  /** Requests that are no longer needed after this. */
  settled: string[];
  /** What goes away with something that is removed. Only a fact has records. */
  removal: { records: number; policies: string[] } | null;
  partial: boolean;
  /** For an addition only. Sent back with the token, so that confirming twice adds one thing. */
  nonce: string | null;
  token: string;
};

const STORAGE_KEY = 'accessgraph.simulation';

/** Some browsers are set to refuse storage. The site then works until the page is closed. */
const storage = {
  get(): string | null {
    try {
      return localStorage.getItem(STORAGE_KEY);
    } catch {
      return null;
    }
  },
  set(simulation: string) {
    try {
      localStorage.setItem(STORAGE_KEY, simulation);
    } catch {
      // Nothing to do. A refresh starts a new company.
    }
  },
};

/** The company on this page, once it is open. */
let opened: string | undefined;

export class ApiError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
  }
}

async function send<T>(method: string, path: string, viewAs?: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = {};
  if (viewAs) headers['View-As'] = viewAs;
  if (body) headers['Content-Type'] = 'application/json';
  let response: Response;
  let text: string;
  try {
    response = await fetch(`/api/simulations${path}`, { method, headers, body: body ? JSON.stringify(body) : undefined });
    text = await response.text();
  } catch {
    throw new Error('The server could not be reached. Check your connection and try again.');
  }
  if (!response.ok) {
    let message = 'The server could not answer. Try again in a moment.';
    try {
      message = JSON.parse(text).message ?? message;
    } catch {
      // Not every error has a JSON body.
    }
    if (message.startsWith('Unknown id')) message = 'Something here no longer exists. Refresh the page to see what changed.';
    // Unused companies are deleted, perhaps while this page stayed open. Loading the page again starts a new one.
    if (response.status === 404 && opened && message === `Unknown simulation ${opened}`) location.reload();
    throw new ApiError(response.status, message);
  }
  return (text ? JSON.parse(text) : undefined) as T;
}

/** Returns to this browser's simulation, or starts a new one if there is none or the server no longer has it. */
export async function openSimulation(): Promise<string> {
  const saved = storage.get();
  if (saved) {
    try {
      await getPeople(saved);
      return (opened = saved);
    } catch (error) {
      if (!(error instanceof ApiError) || (error.status !== 404 && error.status !== 400)) throw error;
    }
  }
  const { simulation } = await send<{ simulation: string }>('POST', '');
  storage.set(simulation);
  return (opened = simulation);
}

export const getPeople = (id: string) => send<Person[]>('GET', `/${id}/people`);

export const getChart = (id: string) => send<Chart>('GET', `/${id}/chart`);

export const reset = (id: string) => send<void>('POST', `/${id}/reset`);
export const getWorkspace = (id: string, viewAs: string) => send<Workspace>('GET', `/${id}/workspace`, viewAs);
export const getCompany = (id: string, viewAs: string) => send<Company>('GET', `/${id}/administration`, viewAs);
export const getReport = (id: string, viewAs: string) => send<Report>('GET', `/${id}/access`, viewAs);
export const getHistory = (id: string, viewAs: string) => send<HistoryEvent[]>('GET', `/${id}/history`, viewAs);
export const previewChange = (id: string, viewAs: string, change: Change) =>
  send<Preview>('POST', `/${id}/changes/preview`, viewAs, change);
export const confirmChange = (id: string, viewAs: string, change: Change, { nonce, token }: Preview) =>
  send<void>('POST', `/${id}/changes`, viewAs, { change, nonce, token });
export const getMap = (id: string, viewAs: string, employee: string) => send<AccessMap>('GET', `/${id}/map/${employee}`, viewAs);
export const explain = (id: string, viewAs: string, employee: string, document: string, access: Access) =>
  send<Result>('POST', `/${id}/decisions`, viewAs, {
    employee,
    action: access.action,
    resource: document,
    project: access.project,
    mode: 'explain',
  });
