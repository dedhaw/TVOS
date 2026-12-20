import { claimTv, tvCheck } from './lib/tv';

export default async function globalSetup(): Promise<void> {
  if (process.env.TV_SKIP_LOCK === '1') return;
  tvCheck(); // throws if another agent holds the TV (auto-claims if free)
  claimTv('playwright e2e: now-playing-backdrop');
}
