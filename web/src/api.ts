/** Requests to the Java server. The server makes every access decision. This page only displays them. */

export type Person = { id: string; name: string };
export type Access = { action: string; allowed: boolean; project: string | null };
export type Doc = { id: string; name: string; type: string; sensitivity: string; access: Access[] };
export type Profile = {
  name: string;
  departments: string[];
  projects: string[];
  roles: { role: string; scope: string | null }[];
  attributes: { label: string; value: unknown }[];
};
export type Outcome = 'PASSED' | 'FAILED' | 'UNKNOWN_TARGET' | 'UNKNOWN_CONDITION' | 'NOT_APPLICABLE' | 'SKIPPED';
export type Check = { name: string; kind: 'REQUIREMENT' | 'GRANT'; outcome: Outcome };
export type Result = { decision: 'PERMIT' | 'DENY'; trace: Check[] };

export type ScopeType = 'COMPANY' | 'DEPARTMENT' | 'PROJECT';
export type RoleAssignment = { role: string; type: ScopeType; scope: string | null };
export type OwnerType = 'DEPARTMENT' | 'PROJECT' | 'EMPLOYEE';
export type PersonDetails = {
  name: string;
  roles: RoleAssignment[] | null;
  departments: string[] | null;
  projects: string[] | null;
  attributes: Record<string, unknown> | null;
};
export type DocumentDetails = {
  name: string;
  type: string;
  sensitivity: string;
  ownerType: OwnerType;
  owner: string;
  projects: string[];
};
export type PlaceType = 'DEPARTMENT' | 'PROJECT';
/** Waits for any one of the approvers, or for an administrator when there are none. */
export type JoinRequest = {
  employee: string;
  name: string;
  placeType: PlaceType;
  place: string;
  placeName: string;
  requestedBy: string;
  approvers: string[];
  canApprove: boolean;
  canTakeBack: boolean;
};
/** The parts of the company that this person needs for administration. A part they may not use is null. */
export type Company = {
  departments: Record<string, { name: string; parent: string | null }>;
  projects: Record<string, { name: string; department: string | null }>;
  roles: Record<string, string>;
  people: Record<string, PersonDetails>;
  attributes: Record<string, { label: string; type: string }> | null;
  documents: Record<string, DocumentDetails> | null;
  documentTypes: string[];
  sensitivities: string[];
  policies: { id: string; name: string; kind: 'REQUIREMENT' | 'GRANT'; enabled: boolean }[] | null;
  /** The roles this person may give out. */
  assignableRoles: string[];
  /** For each role, the roles its holders may give out. Leaves out the administrator role, which cannot be delegated. */
  delegations: Record<string, string[]> | null;
  /** The requests this person can answer or made themselves. */
  requests: JoinRequest[];
};
export type Change =
  | { type: 'move_department'; department: string; parent: string | null }
  | { type: 'assign_role' | 'remove_role'; employee: string; role: string; scopeType: ScopeType; scope: string | null }
  | { type: 'delegate_roles'; role: string; assignable: string[] }
  | { type: 'enable_policy'; policy: string; enabled: boolean }
  | {
      type: 'save_person';
      person: string | null;
      name: string;
      departments: string[];
      projects: string[];
      attributes: Record<string, unknown>;
    }
  | { type: 'approve_join' | 'decline_join'; employee: string; placeType: PlaceType; place: string }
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
/** Partial previews cover only documents that this person can see. Joining a waiting place needs approval first. */
export type Preview = {
  effects: Effect[];
  waiting: { place: string; approvers: string[] }[];
  partial: boolean;
  token: string;
};

const STORAGE_KEY = 'accessgraph.simulation';

export class ApiError extends Error {
  constructor(readonly status: number, message: string) {
    super(message);
  }
}

async function send<T>(method: string, path: string, viewAs?: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = {};
  if (viewAs) headers['View-As'] = viewAs;
  if (body) headers['Content-Type'] = 'application/json';
  const response = await fetch(`/api/simulations${path}`, {
    method,
    headers,
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await response.text();
  if (!response.ok) {
    let message = `The server answered with status ${response.status}`;
    try {
      message = JSON.parse(text).message ?? message;
    } catch {
      // Not every error has a JSON body.
    }
    throw new ApiError(response.status, message);
  }
  return (text ? JSON.parse(text) : undefined) as T;
}

/** Returns to this browser's simulation, or starts a new one if there is none or the server no longer has it. */
export async function openSimulation(): Promise<{ id: string; people: Person[] }> {
  const saved = localStorage.getItem(STORAGE_KEY);
  if (saved) {
    try {
      return { id: saved, people: await getPeople(saved) };
    } catch (error) {
      if (!(error instanceof ApiError) || (error.status !== 404 && error.status !== 400)) throw error;
    }
  }
  const { simulation } = await send<{ simulation: string }>('POST', '');
  localStorage.setItem(STORAGE_KEY, simulation);
  return { id: simulation, people: await getPeople(simulation) };
}

export const getPeople = (id: string) => send<Person[]>('GET', `/${id}/people`);

export const reset = (id: string) => send<void>('POST', `/${id}/reset`);
export const getProfile = (id: string, viewAs: string) => send<Profile>('GET', `/${id}/profile`, viewAs);
export const getPermissions = (id: string, viewAs: string) => send<string[]>('GET', `/${id}/permissions`, viewAs);
export const getDocuments = (id: string, viewAs: string) => send<Doc[]>('GET', `/${id}/documents`, viewAs);
export const getCompany = (id: string, viewAs: string) => send<Company>('GET', `/${id}/administration`, viewAs);
export const previewChange = (id: string, viewAs: string, change: Change) =>
  send<Preview>('POST', `/${id}/changes/preview`, viewAs, change);
export const confirmChange = (id: string, viewAs: string, change: Change, token: string) =>
  send<void>('POST', `/${id}/changes`, viewAs, { change, token });
export const explain = (id: string, viewAs: string, document: string, access: Access) =>
  send<Result>('POST', `/${id}/decisions`, viewAs, {
    employee: viewAs,
    action: access.action,
    resource: document,
    project: access.project,
    mode: 'explain',
  });
