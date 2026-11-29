// The demo sign-in list: a static file generated from the seed rule (50 branches, 3 advisors each; -1 is the manager).
export type DemoStaff = { branch: string; subject: string; role: 'manager' | 'advisor' }
export type DemoGroup = { branch: string; members: DemoStaff[] }

const PICK_KEY = 'staff-pick'

export async function fetchDemoStaff(): Promise<DemoStaff[]> {
  const r = await fetch('/demo-staff.json', { cache: 'no-cache' })
  if (!r.ok) throw new Error(`demo-staff.json: ${r.status}`)
  const list: unknown = await r.json()
  if (!Array.isArray(list) || !list.length) throw new Error('demo-staff.json: expected a non-empty list')
  return list as DemoStaff[]
}

/** The list grouped by branch, in file order. */
export function groupByBranch(list: DemoStaff[]): DemoGroup[] {
  const groups = new Map<string, DemoStaff[]>()
  for (const s of list) {
    const g = groups.get(s.branch)
    if (g) g.push(s)
    else groups.set(s.branch, [s])
  }
  return [...groups].map(([branch, members]) => ({ branch, members }))
}

/** The last pick, or '' when none was saved or it is no longer in the list. */
export function storedPick(list: DemoStaff[]): string {
  let v: string | null = null
  try { v = localStorage.getItem(PICK_KEY) } catch { return '' }
  return v !== null && list.some((s) => s.subject === v) ? v : ''
}
export function rememberPick(subject: string) {
  try { localStorage.setItem(PICK_KEY, subject) } catch { /* private mode: the pick is just not remembered */ }
}
