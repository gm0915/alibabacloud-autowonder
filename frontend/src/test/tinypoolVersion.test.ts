import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

// tinypool before 2.1.2 reads worker options through the prototype chain and re-materialises
// inherited `execArgv`/`env` as own properties on worker_threads.Worker, so a polluted
// Object.prototype executes arbitrary code in every pool worker. tinypool is only a transitive
// dependency of vitest, and the resolved version lives solely in the lockfile: a lockfile
// regeneration without the npm override would silently restore the vulnerable range, and no
// component test would notice. These assertions read the manifests off disk for that reason.
// Paths are built with dirname/resolve because Vite rewrites `new URL(..., import.meta.url)`.
const frontendRoot = resolve(dirname(fileURLToPath(import.meta.url)), '../..');
const packageJsonPath = resolve(frontendRoot, 'package.json');
const packageLockPath = resolve(frontendRoot, 'package-lock.json');

const FIXED_VERSION = [2, 1, 2];

type LockPackage = { version?: string };
type PackageManifest = { overrides?: Record<string, string> };
type PackageLock = { packages?: Record<string, LockPackage> };

function parseVersion(raw: string): number[] {
  const match = /(\d+)\.(\d+)\.(\d+)/.exec(raw);
  if (!match) {
    throw new Error(`unparseable version: ${raw}`);
  }
  return match.slice(1, 4).map(Number);
}

function isAtLeast(raw: string, floor: number[]): boolean {
  const actual = parseVersion(raw);
  for (let index = 0; index < floor.length; index += 1) {
    if (actual[index] !== floor[index]) {
      return actual[index] > floor[index];
    }
  }
  return true;
}

function tinypoolEntries(lock: PackageLock): LockPackage[] {
  return Object.entries(lock.packages ?? {})
    .filter(([packagePath]) => /(?:^|\/)node_modules\/tinypool$/.test(packagePath))
    .map(([, entry]) => entry);
}

describe('tinypool dependency floor', () => {
  it('resolves every tinypool copy to a version that ignores inherited worker options', () => {
    const lock = JSON.parse(readFileSync(packageLockPath, 'utf8')) as PackageLock;
    const entries = tinypoolEntries(lock);

    expect(entries.length).toBeGreaterThan(0);
    for (const entry of entries) {
      expect(entry.version).toBeDefined();
      expect(isAtLeast(entry.version as string, FIXED_VERSION)).toBe(true);
    }
  });

  it('keeps the npm override in package.json so a fresh install cannot fall back', () => {
    const manifest = JSON.parse(readFileSync(packageJsonPath, 'utf8')) as PackageManifest;
    const override = manifest.overrides?.tinypool;

    expect(override).toBeDefined();
    expect(isAtLeast(override as string, FIXED_VERSION)).toBe(true);
  });
});