import { i18n } from '@/shared/i18n';
import { basename } from '@/shared/lib/artifactLinking';
import { filePreviewKind } from '@/shared/ui/FilePreview';
import type { Artifact } from '@/shared/types/workitem';

export const artifactCategories = [
  { key: 'deliverables', get label() { return i18n.t('workitem:artifacts.deliverables'); }, get hint() { return i18n.t('workitem:artifacts.deliverablesHint'); } },
  { key: 'patch', get label() { return i18n.t('workitem:artifacts.patch'); }, get hint() { return i18n.t('workitem:artifacts.patchHint'); } },
  { key: 'handoff', get label() { return i18n.t('workitem:artifacts.handoff'); }, get hint() { return i18n.t('workitem:artifacts.handoffHint'); } },
  { key: 'evidence', get label() { return i18n.t('workitem:artifacts.evidence'); }, get hint() { return i18n.t('workitem:artifacts.evidenceHint'); } },
  { key: 'learning', get label() { return i18n.t('workitem:artifacts.learning'); }, get hint() { return i18n.t('workitem:artifacts.learningHint'); } },
  { key: 'runtime', get label() { return i18n.t('workitem:artifacts.runtime'); }, get hint() { return i18n.t('workitem:artifacts.runtimeHint'); } },
  { key: 'other', get label() { return i18n.t('workitem:artifacts.other'); }, get hint() { return i18n.t('workitem:artifacts.otherHint'); } },
] as const;

type Category = typeof artifactCategories[number]['key'];

export function artifactCategory(artifact: Pick<Artifact, 'type'>): Category {
  switch (artifact.type?.trim().toUpperCase()) {
    case 'DELIVERABLE': return 'deliverables';
    case 'PATCH': return 'patch';
    case 'HANDOFF': return 'handoff';
    case 'EVIDENCE': return 'evidence';
    case 'LEARNING': return 'learning';
    case 'SNAPSHOT':
    case 'RUNTIME':
    case 'DEBUG_LOG':
    case 'LOG':
    case 'TELEMETRY': return 'runtime';
    default: return 'other';
  }
}

// Reading priority is a presentation rule; it does not change the stored artifact type.
export function artifactReadingCategory(artifact: Pick<Artifact, 'type' | 'name'>): Category {
  const category = artifactCategory(artifact);
  const name = basename(artifact.name).toLowerCase();
  if (category === 'runtime') return category;
  if ((category === 'deliverables' && name === 'runtime-source-revision.json')
      || (category === 'handoff' && name === 'metadata.json')) return 'runtime';
  return category;
}

export function artifactsForReadingCategory(artifacts: Artifact[], category: Category): Artifact[] {
  return artifacts.filter(artifact => artifactReadingCategory(artifact) === category)
    .sort((a, b) => readingPriority(a.name) - readingPriority(b.name));
}

function readingPriority(path: string): number {
  const name = basename(path).toLowerCase();
  if (name === 'summary.md') return 0;
  return /(?:^|[-_])(report|summary)\.(md|markdown|html|pdf)$/.test(name) ? 1 : 2;
}

const screenshotOrder = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });

/** Images only, ordered by filename so screenshots page in generation order. */
export function imageArtifactsInNaturalOrder(artifacts: Artifact[]): Artifact[] {
  return artifacts
    .filter(artifact => filePreviewKind(artifact.name) === 'image')
    .sort((left, right) => screenshotOrder.compare(basename(left.name), basename(right.name)) || left.id - right.id);
}
