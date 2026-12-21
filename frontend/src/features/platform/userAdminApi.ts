import { apiClient } from '@/shared/api/client';
import type { UserIdentityDisplayFields } from './userIdentityDisplay';

export type UserAdminStatus = 'NORMAL' | 'PENDING_REVIEW' | 'DELETED' | 'DEACTIVATED';
export type UserAdminStatusFilter = UserAdminStatus | 'ALL';
export type UserAdminTypeFilter = 'ALL' | 'USER' | 'ADMIN';
export type UserAdminPermissionFilter = 'ALL' | 'ALLOWED' | 'BLOCKED';
export type WorkspaceAccessLevel = 'READ_ONLY' | 'READ_WRITE' | 'ADMIN';
export type RegistrationReviewDecision = 'APPROVE' | 'REJECT';
export const REJECT_DECISION: RegistrationReviewDecision = 'REJECT';

export interface UserAdminUser extends UserIdentityDisplayFields {
  id: number;
  username: string;
  nickname: string | null;
  email: string | null;
  phone: string | null;
  status: UserAdminStatus;
  isAdmin: boolean | null;
  createdAt: string | null;
  lastLoginAt: string | null;
  deletedAt: string | null;
  deletedById: number | null;
  deletedByName: string | null;
  editable: boolean | null;
  restorable: boolean | null;
  canCreateWorkspace?: boolean | null;
  workspaceCreationEditable?: boolean | null;
  workspaceCreationGlobalDefaultAllowed?: boolean | null;
  workspaceCreationAdminLocked?: boolean | null;
}

export interface UserAdminList {
  totalAll: number;
  total: number;
  pageNum: number;
  pageSize: number;
  list: UserAdminUser[];
}

export interface UserAdminWorkspace {
  workspaceId: number;
  name: string;
  accessLevel: WorkspaceAccessLevel;
  isOwner: boolean | null;
  joinedAt: string | null;
}

export interface UserAdminImIdentity {
  provider: string;
  externalUserId: string | null;
  configured: boolean;
  platformReady: boolean;
  testAvailable: boolean;
}

export interface UserAdminListParams {
  keyword: string;
  status: UserAdminStatusFilter;
  type: UserAdminTypeFilter;
  permission: UserAdminPermissionFilter;
  page: number;
  size: number;
}

/** 目录同步来源（平台管理员可见的 IdP 来源清单）。 */
export interface DirectorySource {
  id: number;
  name: string;
}

export type DirectoryOrganizationKind = 'DEPARTMENT' | 'GROUP';

export interface DirectorySnapshotOrganization {
  id: string;
  name: string;
  kind: DirectoryOrganizationKind;
  parentId?: string | null;
  managerId?: string | null;
}

export interface DirectorySnapshotRecord {
  sourceMemberId: string;
  scimExternalId?: string | null;
  displayName: string | null;
  departmentIds: string[];
  primaryDepartmentId?: string | null;
  groupIds?: string[];
  userId?: number | null;
  username?: string | null;
  creationOrigin?: string | null;
  managedSources?: string[];
}

export interface DirectorySnapshot {
  sourceId: number;
  sourceName: string;
  lastSuccessfulSyncAt?: string | null;
  organizations: DirectorySnapshotOrganization[];
  records: DirectorySnapshotRecord[];
}

/** 平台注册用户（creationOrigin=SELF_REGISTRATION）的只读列表行。 */
export interface RegisteredUser {
  id: number;
  username: string;
  nickname: string | null;
  creationOrigin: 'SELF_REGISTRATION';
  email?: string | null;
  status?: UserAdminStatus | null;
  isAdmin?: boolean | null;
  canCreateWorkspace?: boolean | null;
  /** 老数据可能缺少该字段；缺失与空数组在产品语义上不同，界面必须区分。 */
  managedSources?: string[] | null;
}

export interface RegisteredUserList {
  pageNum: number;
  pageSize: number;
  total: number;
  list: RegisteredUser[];
}

export interface RegisteredUserListParams {
  keyword?: string;
  status?: UserAdminStatusFilter;
  type?: UserAdminTypeFilter;
  canCreateWorkspace?: boolean;
  page: number;
  size: number;
}

export interface UserAdminProfileUpdate {
  nickname: string;
  email: string;
  phone: string;
}

export interface UserAdminPasswordReset {
  newPassword: string;
  confirmPassword: string;
}

export const USER_ADMIN_QUERY_KEY_ROOT = ['platform-users'] as const;
export const USER_ADMIN_LIST_QUERY_KEY = ['platform-users', 'list'] as const;

export function userAdminListQueryKey(params: UserAdminListParams) {
  return [...USER_ADMIN_LIST_QUERY_KEY, params.keyword, params.status, params.type, params.permission, params.page, params.size] as const;
}

export function userAdminDetailQueryKey(userId: number) {
  return ['platform-users', 'detail', userId] as const;
}

export function userAdminWorkspacesQueryKey(userId: number) {
  return ['platform-users', 'workspaces', userId] as const;
}

export function userAdminImQueryKey(userId: number) {
  return ['platform-users', 'im-identity', userId] as const;
}

// 目录数据与注册用户使用独立的键根：用户视图互不复用缓存，切换视图不会看到上一个视图的旧行。
export const DIRECTORY_SOURCES_QUERY_KEY = ['platform-directory', 'sources'] as const;
export const REGISTERED_USERS_QUERY_KEY = ['platform-registered-users'] as const;

export function directorySnapshotQueryKey(sourceId: number) {
  return ['platform-directory', 'snapshot', sourceId] as const;
}

export function registeredUserListQueryKey(params: RegisteredUserListParams) {
  return [
    ...REGISTERED_USERS_QUERY_KEY,
    params.keyword ?? '',
    params.status ?? 'ALL',
    params.type ?? 'ALL',
    params.canCreateWorkspace ?? 'ALL',
    params.page,
    params.size,
  ] as const;
}

const USER_ADMIN_PATH = '/api/platform/users';
const DIRECTORY_PATH = '/api/platform/directory';
const REGISTERED_USERS_PATH = '/api/platform/users/by-origin/registered';

export async function getUserAdminList(params: UserAdminListParams): Promise<UserAdminList> {
  const keyword = params.keyword.trim();
  const resp = await apiClient.get<UserAdminList>(USER_ADMIN_PATH, {
    params: {
      ...(keyword ? { keyword } : {}),
      ...(params.status !== 'ALL' ? { status: params.status } : {}),
      ...(params.type !== 'ALL' ? { type: params.type } : {}),
      ...(params.permission !== 'ALL' ? { canCreateWorkspace: params.permission === 'ALLOWED' } : {}),
      page: params.page,
      size: params.size,
    },
  });
  return resp.data;
}

/** 注册审核：通过转正常状态，拒绝复用逻辑删除。 */
export async function reviewUserRegistration(
  userId: number,
  decision: RegistrationReviewDecision,
): Promise<UserAdminUser> {
  const resp = await apiClient.post<UserAdminUser>(`${USER_ADMIN_PATH}/${userId}/registration-review`, { decision });
  return resp.data;
}

/** 平台级个人空间创建授权；全局开启时服务端拒绝。 */
export async function updateUserWorkspaceCreationPermission(
  userId: number,
  allowed: boolean,
): Promise<UserAdminUser> {
  const resp = await apiClient.put<UserAdminUser>(
    `${USER_ADMIN_PATH}/${userId}/workspace-creation-permission`,
    { allowed },
  );
  return resp.data;
}

export async function getUserAdminDetail(userId: number): Promise<UserAdminUser> {
  const resp = await apiClient.get<UserAdminUser>(`${USER_ADMIN_PATH}/${userId}`);
  return resp.data;
}

export async function updateUserAdminProfile(
  userId: number,
  payload: UserAdminProfileUpdate,
): Promise<UserAdminUser> {
  const resp = await apiClient.put<UserAdminUser>(`${USER_ADMIN_PATH}/${userId}/profile`, payload);
  return resp.data;
}

export async function resetUserAdminPassword(
  userId: number,
  payload: UserAdminPasswordReset,
): Promise<void> {
  await apiClient.post(`${USER_ADMIN_PATH}/${userId}/password`, payload);
}

export async function deleteUserAdmin(userId: number, confirmUsername: string): Promise<void> {
  await apiClient.post(`${USER_ADMIN_PATH}/${userId}/delete`, { confirmUsername });
}

export async function restoreUserAdmin(userId: number): Promise<void> {
  await apiClient.post(`${USER_ADMIN_PATH}/${userId}/restore`);
}

export async function listUserAdminWorkspaces(userId: number): Promise<UserAdminWorkspace[]> {
  const resp = await apiClient.get<UserAdminWorkspace[]>(`${USER_ADMIN_PATH}/${userId}/workspaces`);
  return resp.data;
}

export async function addUserAdminWorkspace(
  userId: number,
  workspaceId: number,
  accessLevel: WorkspaceAccessLevel,
): Promise<UserAdminWorkspace[]> {
  const resp = await apiClient.post<UserAdminWorkspace[]>(`${USER_ADMIN_PATH}/${userId}/workspaces`, {
    workspaceId,
    accessLevel,
  });
  return resp.data;
}

export async function updateUserAdminWorkspaceLevel(
  userId: number,
  workspaceId: number,
  accessLevel: WorkspaceAccessLevel,
): Promise<UserAdminWorkspace[]> {
  const resp = await apiClient.put<UserAdminWorkspace[]>(
    `${USER_ADMIN_PATH}/${userId}/workspaces/${workspaceId}`,
    { accessLevel },
  );
  return resp.data;
}

export async function removeUserAdminWorkspace(
  userId: number,
  workspaceId: number,
): Promise<UserAdminWorkspace[]> {
  const resp = await apiClient.delete<UserAdminWorkspace[]>(
    `${USER_ADMIN_PATH}/${userId}/workspaces/${workspaceId}`,
  );
  return resp.data;
}

export async function listUserAdminImIdentities(userId: number): Promise<UserAdminImIdentity[]> {
  const resp = await apiClient.get<UserAdminImIdentity[]>(`${USER_ADMIN_PATH}/${userId}/im-identity`);
  return resp.data;
}

export async function updateUserAdminImIdentity(
  userId: number,
  provider: string,
  externalUserId: string,
): Promise<UserAdminImIdentity> {
  const resp = await apiClient.put<UserAdminImIdentity>(
    `${USER_ADMIN_PATH}/${userId}/im-identity/${encodeURIComponent(provider)}`,
    { externalUserId },
  );
  return resp.data;
}

export async function sendUserAdminImTest(userId: number, provider: string): Promise<void> {
  await apiClient.post(`${USER_ADMIN_PATH}/${userId}/im-identity/${encodeURIComponent(provider)}/test`);
}

/** 目录同步来源清单；后端以 items 包裹，缺失时按空列表处理。 */
export async function fetchDirectorySources(): Promise<DirectorySource[]> {
  const resp = await apiClient.get<{ items?: DirectorySource[] }>(`${DIRECTORY_PATH}/sources`);
  return resp.data?.items ?? [];
}

/** 单个来源的目录快照（组织树 + 成员记录），只读。 */
export async function fetchDirectorySnapshot(sourceId: number): Promise<DirectorySnapshot> {
  const resp = await apiClient.get<DirectorySnapshot>(
    `${DIRECTORY_PATH}/sources/${encodeURIComponent(String(sourceId))}/snapshot`,
  );
  return resp.data;
}

/** 平台自助注册用户：只读分页列表，支持关键字与状态筛选。 */
export async function getRegisteredUsers(params: RegisteredUserListParams): Promise<RegisteredUserList> {
  const keyword = params.keyword?.trim() ?? '';
  const resp = await apiClient.get<RegisteredUserList>(REGISTERED_USERS_PATH, {
    params: {
      ...(keyword ? { keyword } : {}),
      ...(params.status && params.status !== 'ALL' ? { status: params.status } : {}),
      ...(params.type && params.type !== 'ALL' ? { type: params.type } : {}),
      ...(typeof params.canCreateWorkspace === 'boolean' ? { canCreateWorkspace: params.canCreateWorkspace } : {}),
      page: params.page,
      size: params.size,
    },
  });
  return resp.data;
}
