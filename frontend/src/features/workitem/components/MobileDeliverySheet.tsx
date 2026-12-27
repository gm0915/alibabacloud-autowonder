import { useLayoutEffect, useRef, useState } from 'react';
import { Button, DatePicker, Drawer } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { AwStrokeIcon } from '@/shared/ui/AwStrokeIcon';
import { readClarificationPrefill } from '../clarification/prefill';
import { useDeliveryTargets } from './DeliveryTargetFields';
import './mobileDeliverySheet.css';

interface Props {
  workitemId: number | string;
  reassign: boolean;
  busy: boolean;
  onSubmit: (squadId: number, agentId: number, scheduledStartAt?: string) => Promise<string | undefined> | undefined;
  onClose: () => void;
}

export function MobileDeliverySheet({ workitemId, reassign, busy, onSubmit, onClose }: Props) {
  const { t } = useTranslation('workitem');
  const [initial] = useState(() => reassign ? null : readClarificationPrefill(workitemId));
  const [squadId, setSquadId] = useState(initial?.squadId);
  const [agentId, setAgentId] = useState(initial?.agentId);
  const [later, setLater] = useState(false);
  const [date, setDate] = useState<Dayjs | null>(null);
  const [picking, setPicking] = useState(false);
  const [error, setError] = useState<string>();
  const [expired, setExpired] = useState(false);
  const scheduleField = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    if (later) scheduleField.current?.scrollIntoView?.({ block: 'nearest' });
  }, [later, expired]);
  const { squads, members, squadOptions, memberOptions } = useDeliveryTargets(squadId);
  const selectedSquad = squadOptions.find(option => option.value === squadId);
  const selectedAgent = memberOptions.find(option => option.value === agentId);
  const loadError = squads.isError || members.isError;
  const emptySquad = selectedSquad && members.isSuccess && !memberOptions.length;
  const valid = !picking && !loadError && selectedSquad && selectedAgent && (!later || (date && !expired));
  const title = reassign ? t('start.reassign') : t('start.title');

  async function submit() {
    if (busy || !valid || !selectedSquad || !selectedAgent) return;
    // A time that was valid when selected may have passed while the sheet stayed open.
    if (later && !date?.isAfter(dayjs())) {
      setExpired(true);
      return;
    }
    setError(undefined);
    setError(await onSubmit(selectedSquad.value, selectedAgent.value, later ? date?.toISOString() : undefined));
  }

  return (
    <Drawer open placement="bottom" height="auto" rootClassName="aw-wi-delivery-sheet"
      title={title} onClose={busy ? undefined : onClose} maskClosable={!busy && !picking} keyboard={!busy && !picking} closable={!busy}
      footer={<>
        <Button disabled={busy} onClick={onClose}>{t('schedule.cancelEdit')}</Button>
        <Button type="primary" disabled={!valid} loading={busy} onClick={submit}>{title}</Button>
      </>}>
      <label htmlFor="squadId">{t('create.deliverySquad')}</label>
      <div className="aw-delivery-select">
        <select id="squadId" required disabled={busy || squads.isLoading} value={selectedSquad?.value ?? ''}
          onChange={event => { setSquadId(Number(event.target.value)); setAgentId(undefined); setError(undefined); }}>
          <option value="" disabled>{squads.isLoading ? t('assignment.loading')
            : squads.isSuccess && !squadOptions.length ? t('list.squadNoData') : t('start.squadPlaceholder')}</option>
          {squadOptions.map(s => <option key={s.value} value={s.value}>{s.label}</option>)}
        </select>
        <AwStrokeIcon name="chev-d" size={16} />
      </div>
      <label htmlFor="agentId">{t('start.agent')}</label>
      <div className="aw-delivery-select">
        <select id="agentId" required disabled={busy || !selectedSquad || !memberOptions.length}
          value={selectedSquad && selectedAgent ? selectedAgent.value : ''}
          onChange={event => { setAgentId(Number(event.target.value)); setError(undefined); }}>
          <option value="" disabled>{!selectedSquad ? t('start.chooseSquadFirst')
            : members.isLoading ? t('assignment.loading') : emptySquad ? t('clarification.noAgents') : t('start.memberPlaceholder')}</option>
          {memberOptions.map(m => <option key={m.value} value={m.value}>{m.label}</option>)}
        </select>
        <AwStrokeIcon name="chev-d" size={16} />
      </div>
      {emptySquad && <div role="alert">{t('start.emptySquad')}</div>}
      {loadError && <div role="alert">
        {squads.isError ? t('list.squadLoadFailed') : t('list.creatorLoadFailed')}
        <Button type="link" onClick={() => void (squads.isError ? squads : members).refetch()}>{t('delivery.retry')}</Button>
      </div>}

      <h3>{t('start.executionTime')}</h3>
      <div className="aw-delivery-time" role="group" aria-label={t('start.executionTime')}>
        {[false, true].map(scheduled => (
          <button key={String(scheduled)} type="button" aria-pressed={later === scheduled} disabled={busy}
            onClick={() => {
              // Unmounting an open picker does not emit onOpenChange(false).
              if (!scheduled) setPicking(false);
              setLater(scheduled);
              setError(undefined);
            }}>
            <AwStrokeIcon name={scheduled ? 'clock' : 'play'} size={15} />
            {scheduled ? t('schedule.aria') : t('schedule.executeNow')}
          </button>
        ))}
      </div>
      {later && <div ref={scheduleField}>
        <DatePicker
          className="aw-delivery-date"
          classNames={{ popup: { root: 'aw-delivery-calendar' } }}
          aria-label={t('schedule.planned')}
          aria-invalid={expired}
          placeholder={t('schedule.planned')}
          inputReadOnly
          showNow={false}
          showTime={{ format: 'HH:mm', showSecond: false }}
          format="YYYY-MM-DD HH:mm"
          value={date}
          disabled={busy}
          disabledDate={day => day.isBefore(dayjs(), 'day')}
          onOpenChange={setPicking}
          onChange={value => {
            setDate(value);
            setError(undefined);
            setExpired(!!value && !value.isAfter(dayjs()));
          }}
        />
        {expired && <div role="alert">{t('schedule.futureRequired')}</div>}
      </div>}
      {error && <div role="alert">{error}</div>}
    </Drawer>
  );
}
