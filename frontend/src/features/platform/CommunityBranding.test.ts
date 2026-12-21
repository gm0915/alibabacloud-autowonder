import { expect, it } from 'vitest';
import { DEFAULT_BRANDING } from './brandingApi';

it('uses the fresh installation theme without assuming a deployment host', () => {
  expect(DEFAULT_BRANDING).toMatchObject({
    domain: null,
    themeKey: 'alicloud-blue',
    primaryColor: '#0064C8',
  });
});
