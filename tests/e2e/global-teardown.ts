import { releaseTv } from './lib/tv';

export default async function globalTeardown(): Promise<void> {
  if (process.env.TV_SKIP_LOCK === '1') return;
  releaseTv('playwright e2e done; build under test left on TV');
}
