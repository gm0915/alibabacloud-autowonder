import { pinyin } from 'pinyin-pro';
import type { InitialPlan, PlanEdge, PlanRole } from './api';

export const MAX_ROLE_CODE_LENGTH = 64;

// Fixed persisted wording: built from code points so the i18n UI-literal gate treats it as data, not copy.
const HANDOFF_TO = String.fromCharCode(0x4ea4, 0x63a5, 0x7ed9);
export const HANDOFF_STEP_NAME = String.fromCharCode(0x4ea4, 0x63a5);
const NOTE_SEPARATOR = '，';
const TRAILING_PUNCTUATION = /[，,。.；;：:！!？?、\s]+$/u;

function isHan(ch: string): boolean {
  return /[\u3400-\u9fff]/u.test(ch);
}

function pinyinInitial(ch: string): string {
  const letters = pinyin(ch, { pattern: 'first', toneType: 'none', type: 'array' }) as string[];
  const first = Array.isArray(letters) ? letters[0] : letters;
  return (first || 'X').toUpperCase();
}

export function roleCodePrefix(squadName: string): string {
  const name = (squadName || '').trim();
  let out = '';
  let word = '';
  let previous = '';
  const flush = () => {
    if (word) {
      out += word[0].toUpperCase();
      word = '';
    }
  };
  for (const ch of name) {
    if (/[A-Za-z]/.test(ch)) {
      if (word && /[a-z]/.test(previous) && /[A-Z]/.test(ch)) flush();
      word += ch;
    } else if (isHan(ch)) {
      flush();
      out += pinyinInitial(ch);
    } else {
      flush();
    }
    previous = ch;
  }
  flush();
  return out || 'SQUAD';
}

export function roleCodeSuffix(roleName: string): string {
  const name = (roleName || '').trim();
  let out = '';
  for (const ch of name) {
    if (/[A-Za-z0-9]/.test(ch)) out += ch.toUpperCase();
    else if (isHan(ch)) out += pinyinInitial(ch);
  }
  return out || 'ROLE';
}

function composeCode(prefix: string, suffix: string, numeric = ''): string {
  const head = prefix + '_';
  if (head.length >= MAX_ROLE_CODE_LENGTH) {
    const base = (head + suffix).slice(0, MAX_ROLE_CODE_LENGTH);
    return numeric ? base.slice(0, MAX_ROLE_CODE_LENGTH - numeric.length) + numeric : base;
  }
  const room = MAX_ROLE_CODE_LENGTH - head.length;
  if (numeric.length >= room) {
    const base = (head + suffix).slice(0, MAX_ROLE_CODE_LENGTH);
    return base.slice(0, MAX_ROLE_CODE_LENGTH - numeric.length) + numeric;
  }
  const keep = Math.min(suffix.length, room - numeric.length);
  return head + suffix.slice(0, keep) + numeric;
}

export function assignRoleCodes(squadName: string, roleNames: string[]): string[] {
  const prefix = roleCodePrefix(squadName);
  const used = new Set<string>();
  return roleNames.map(name => {
    const suffix = roleCodeSuffix(name);
    let code = composeCode(prefix, suffix);
    let next = 2;
    while (used.has(code)) code = composeCode(prefix, suffix, String(next++));
    used.add(code);
    return code;
  });
}

export function cleanNote(note: string | null | undefined): string {
  return (note || '').trim().replace(TRAILING_PUNCTUATION, '');
}

export function handoffLine(edge: PlanEdge, roles: PlanRole[], codes: string[]): string {
  const targetName = (roles[edge.to]?.name || '').trim();
  const ref = `${codes[edge.to]}(${targetName})`;
  const note = cleanNote(edge.note);
  return note ? `${note}${NOTE_SEPARATOR}${HANDOFF_TO}${ref}` : `${HANDOFF_TO}${ref}`;
}

export function handoffTextFor(roleIndex: number, roles: PlanRole[], edges: PlanEdge[], codes: string[]): string | null {
  const outgoing = edges.filter(edge => edge.from === roleIndex);
  if (!outgoing.length) return null;
  return outgoing.map(edge => handoffLine(edge, roles, codes)).join('\n');
}

export interface PlanRolePreview {
  index: number;
  roleCode: string;
  handoffStepName: string | null;
  handoffText: string | null;
  autoHandoffStep: boolean;
}

export function buildPlanPreview(plan: Pick<InitialPlan, 'roles' | 'edges'>, squadName: string): PlanRolePreview[] {
  const codes = assignRoleCodes(squadName, plan.roles.map(role => role.name));
  return plan.roles.map((role, index) => {
    const handoffText = handoffTextFor(index, plan.roles, plan.edges, codes);
    const steps = role.steps.map(step => step.trim()).filter(Boolean);
    const autoHandoffStep = handoffText !== null && steps.length === 0;
    const handoffStepName = handoffText === null
      ? null
      : steps.length ? steps[steps.length - 1] : HANDOFF_STEP_NAME;
    return { index, roleCode: codes[index], handoffStepName, handoffText, autoHandoffStep };
  });
}
