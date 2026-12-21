import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import { i18n } from '@/shared/i18n';
import { ParticipationDistribution } from './ParticipationPanels';

afterEach(cleanup);

const average = { totalDurationSeconds: 90, humanDurationSeconds: 30, agentDurationSeconds: 60 };

it('shows donut arc tooltips on hover and click', () => {
  const { container } = render(<ParticipationDistribution average={average} />);
  const circles = container.querySelectorAll<SVGCircleElement>('.participation-donut circle');
  expect(circles).toHaveLength(3);

  fireEvent.mouseEnter(circles[1]);
  expect(screen.getByRole('status')).toHaveTextContent(i18n.t('insights:participation.daily.legendHuman'));
  expect(screen.getByRole('status')).toHaveTextContent('33.3%');

  fireEvent.click(circles[2]);
  expect(screen.getByRole('status')).toHaveTextContent(i18n.t('insights:participation.daily.legendAgent'));
  expect(screen.getByRole('status')).toHaveTextContent('66.7%');
});

it('shows distribution legend tooltips on hover and click', () => {
  const { container } = render(<ParticipationDistribution average={average} />);
  const legends = container.querySelectorAll<HTMLElement>('.participation-dist-value');
  expect(legends).toHaveLength(2);

  fireEvent.mouseEnter(legends[0]);
  expect(screen.getByRole('status')).toHaveTextContent(i18n.t('insights:participation.daily.legendHuman'));
  expect(screen.getByRole('status')).toHaveTextContent('33.3%');

  fireEvent.click(legends[1]);
  expect(screen.getByRole('status')).toHaveTextContent(i18n.t('insights:participation.daily.legendAgent'));
  expect(screen.getByRole('status')).toHaveTextContent('66.7%');
});
