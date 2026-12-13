export type BoxJoin = { kind?: 'phone'; token: string; expiresAt: string; apiUrl: string | null }

/** The command that makes a machine one of your computers, run on the machine itself. */
export function joinCommand(join: BoxJoin): string {
  // Nuphos Cloud is the CLI's default; only another deployment (self-hosted, dev) names itself.
  const api =
    join.apiUrl && join.apiUrl !== 'https://api.nuphos.ai' ? ` --api-url ${join.apiUrl}` : ''

  // The installer starts `nuphos agent` when given a token, so a PATH without it does not matter.
  return `curl -fsSL https://nuphos.ai/install | sh -s -- --join ${join.token}${api}`
}

export function phonePairingLink(server: string, token: string): string {
  return `nuphos-phone://pair?server=${encodeURIComponent(server)}#${token}`
}
