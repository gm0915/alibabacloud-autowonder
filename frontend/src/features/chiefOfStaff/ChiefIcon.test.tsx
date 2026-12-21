import { render } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { ChiefIcon } from './ChiefIcon';

describe('ChiefIcon', () => {
  it.each([16, 24])('renders at %ipx without a separate image request', size => {
    const { container } = render(<ChiefIcon size={size} />);
    const icon = container.querySelector('.aw-chief-icon');
    expect(icon?.tagName.toLowerCase()).toBe('svg');
    expect(icon).toHaveAttribute('width', String(size));
    expect(icon).toHaveAttribute('height', String(size));
    expect(icon).toHaveAttribute('aria-hidden', 'true');
    expect(container.querySelector('img, image')).toBeNull();
  });

  it('keeps each gradient reference within its own icon', () => {
    const { container } = render(<><ChiefIcon /><ChiefIcon /></>);
    const icons = [...container.querySelectorAll('svg')];
    expect(icons).toHaveLength(2);
    const ids = icons.map(icon => {
      const gradient = icon.querySelector('linearGradient');
      expect(gradient?.id).toBeTruthy();
      expect(icon.querySelector('path')?.getAttribute('stroke')).toBe(`url(#${gradient?.id})`);
      return gradient?.id;
    });
    expect(new Set(ids).size).toBe(2);
  });
});
