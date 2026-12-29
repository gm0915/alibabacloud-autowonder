import type { Root, Blockquote } from 'mdast';

export interface HelpChapter {
  id: string;
  title: string;
  markdown: string;
  sections: { id: string; title: string; navTitle?: string; level?: 2 | 3 | 4 }[];
}

// Both the in-app Help Center and the static Pages renderer use this chapter order.
export function assembleHelpChapters(
  data: HelpChapter[],
  runtimeHooks: { title: string; markdown: string; sections: Record<string, string> },
): HelpChapter[] {
  if (data.length === 0) throw new Error('Empty help corpus');
  const chapters = [...data];
  const referenceIndex = chapters.findIndex(item => item.id === 'best-practices' || item.id === 'faq');
  const { title, markdown, sections } = runtimeHooks;
  chapters.splice(referenceIndex < 0 ? chapters.length : referenceIndex, 0, {
    id: 'runtime-hooks',
    title,
    markdown,
    sections: Object.entries(sections).map(([key, title]) => ({ id: `runtime-hooks-${key}`, title })),
  });
  return chapters;
}

export function helpGroupStarts(groups: { delivery: string; integrations: string; reference: string }): Record<string, string> {
  return {
    'getting-started': groups.delivery,
    qca: groups.integrations,
    'best-practices': groups.reference,
  };
}

export function helpImageSrc(src: string, appearance: 'dark' | 'light'): string {
  return src.replace(/^(\/help\/assets\/[\w-]+-(?:zh-CN|en-US))\.png$/, `$1-${appearance}.png`);
}

// A toolbar, a dialog and a full setup screen have different readable widths
// regardless of the pixel density used to capture them.
const designPreviewWidths: Record<string, number> = {
  entry: 840,
  object: 560,
  options: 680,
  setup: 680,
};

export function helpImageStyle(src: string, size?: { width: number; height: number }) {
  const design = /^\/help\/assets\/design-([\w-]+)-(?:zh-CN|en-US)\.png$/.exec(src)?.[1];
  const width = design ? designPreviewWidths[design] ?? 640 : 960;
  const maxHeight = 'clamp(440px, 65svh, 640px)';
  // Apply the height limit through the aspect ratio so the browser reserves
  // the final height before images load, including when opening a section link.
  if (size) {
    return { maxWidth: `min(100%, ${width}px, ${maxHeight} * ${size.width} / ${size.height})` };
  }
  return { maxWidth: `min(100%, ${width}px)`, maxHeight };
}

export function remarkSectionIds(sections: HelpChapter['sections']) {
  return (tree: Root) => {
    let index = 0;
    for (const node of tree.children) {
      if (node.type === 'heading' && node.depth === (sections[index]?.level ?? 2)) {
        const section = sections[index++];
        if (section) node.data = { ...node.data, hProperties: { ...node.data?.hProperties, id: section.id } };
      }
    }
  };
}

export function remarkChapterLayout(chapterId: string) {
  return (tree: Root) => {
    if (chapterId === 'faq') {
      const groups: Blockquote[] = [];
      for (const node of tree.children) {
        const isQuestion = node.type === 'paragraph'
          && node.children[0]?.type === 'text'
          && /^Q[:：]/.test(node.children[0].value);
        if (isQuestion) {
          node.children = [{ type: 'strong', children: node.children }];
          groups.push({ type: 'blockquote', children: [], data: { hName: 'section', hProperties: { className: ['help-faq'] } } });
        }
        if (node.type === 'paragraph' && node.children[0]?.type === 'text'
          && /^A[:：]/.test(node.children[0].value)) {
          const first = node.children[0];
          node.children = [
            { type: 'strong', children: [{ type: 'text', value: first.value.slice(0, 2) }] },
            { ...first, value: first.value.slice(2) },
            ...node.children.slice(1),
          ];
        }
        if (groups.length > 0) groups[groups.length - 1].children.push(node as Blockquote['children'][number]);
      }
      tree.children = groups;
    }
    if (chapterId === 'im-integration') {
      for (const node of tree.children) {
        if (node.type !== 'paragraph') continue;
        const first = node.children[0];
        if (first?.type !== 'text' || !/^[QA][:：]/.test(first.value)) continue;
        node.children = [
          { type: 'strong', children: [{ type: 'text', value: first.value.slice(0, 2) }] },
          { ...first, value: first.value.slice(2) },
          ...node.children.slice(1),
        ];
      }
    }
    if (chapterId === 'im-integration') {
      for (let index = 0; index < tree.children.length - 1; index++) {
        const first = tree.children[index];
        const second = tree.children[index + 1];
        if (first.type !== 'paragraph' || second.type !== 'paragraph'
          || first.children.length !== 1 || second.children.length !== 1) continue;
        const image = first.children[0];
        const nextImage = second.children[0];
        if (image.type !== 'image' || nextImage.type !== 'image') continue;
        const group = image.url.startsWith('/help/assets/06-') && nextImage.url.startsWith('/help/assets/07-')
          ? 'clarification' : image.url.startsWith('/help/assets/08-') && nextImage.url.startsWith('/help/assets/09-')
            ? 'delivery' : image.url.startsWith('/help/assets/03-') && nextImage.url.startsWith('/help/assets/04-')
              ? 'mcp' : image.url.startsWith('/help/assets/11-') && nextImage.url.startsWith('/help/assets/12-')
                ? 'im' : image.url.startsWith('/help/assets/14-') && nextImage.url.startsWith('/help/assets/15-')
                  ? 'im-project' : null;
        if (!group) continue;
        first.children = group === 'clarification' ? [nextImage, image] : [image, nextImage];
        first.data = { ...first.data, hName: 'div', hProperties: { className: ['help-image-row', `help-image-row-${group}`] } };
        tree.children.splice(index + 1, 1);
      }
    }
    if (chapterId === 'getting-started') {
      const pair = tree.children.find(node => node.type === 'paragraph'
        && node.children.filter(child => child.type === 'image').length === 2);
      if (pair) pair.data = { ...pair.data, hName: 'div', hProperties: { className: ['help-image-pair'] } };
    }
  };
}
