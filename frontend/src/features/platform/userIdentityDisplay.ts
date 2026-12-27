/** Management responses keep local account fields separate from identity-provider display values. */
export interface UserIdentityDisplayFields {
  displayUsername?: string | null;
  /** Undefined supports older APIs; null means the identity provider has not supplied an email. */
  displayEmail?: string | null;
  enterpriseIdentity?: boolean;
}

export function userDisplayUsername(user: UserIdentityDisplayFields & { username: string }): string {
  return user.displayUsername ?? user.username;
}

export function userDisplayEmail(user: UserIdentityDisplayFields & { email: string | null }): string | null {
  return user.displayEmail === undefined ? user.email : user.displayEmail;
}
