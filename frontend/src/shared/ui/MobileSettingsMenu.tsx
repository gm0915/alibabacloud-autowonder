import { useTranslation } from 'react-i18next';
import { Link } from 'react-router-dom';
import { AwStrokeIcon } from './AwStrokeIcon';
import './mobileSettings.css';

export type SettingsEntry = { key: string; label: string; icon: string; description?: string; count?: number };
type BackProps = { title: string; onBack: () => void };

export function MobileSettingsBack({ title, onBack }: BackProps) {
  const { t } = useTranslation('mobile');
  return (
    <div className="ms-back">
      <button type="button" aria-label={t('details.back')} onClick={onBack}>
        <AwStrokeIcon name="chev-l" size={21} />
      </button>
      <h1>{title}</h1>
    </div>
  );
}

export function SettingsEntries({
  items,
  onSelect,
}: {
  items: SettingsEntry[];
  onSelect?: (key: string) => void;
}) {
  return (
    <div className="ms-list">
      {items.map(({ key, label, icon, description, count }) => {
        const content = (
          <>
            <i>
              <AwStrokeIcon name={icon} size={19} />
            </i>
            <span>
              {label}
              {description && <small>{description}</small>}
            </span>
            {!!count && <b>{count}</b>}
            <AwStrokeIcon name="chev-r" size={15} />
          </>
        );
        return onSelect ? (
          <button type="button" key={key} onClick={() => onSelect(key)}>
            {content}
          </button>
        ) : (
          <Link key={key} to={key}>
            {content}
          </Link>
        );
      })}
    </div>
  );
}

export function MobileSettingsMenu({
  title,
  items,
  onSelect,
  onBack,
}: BackProps & {
  items: SettingsEntry[];
  onSelect: (key: string) => void;
}) {
  return (
    <div className="ms-menu">
      <MobileSettingsBack title={title} onBack={onBack} />
      <SettingsEntries items={items} onSelect={onSelect} />
    </div>
  );
}
