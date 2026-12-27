/** React Router accepts the optional trailing slash; every Chief surface must agree. */
export function isChiefRoute(pathname: string): boolean { return /^\/chief\/?$/.test(pathname); }
