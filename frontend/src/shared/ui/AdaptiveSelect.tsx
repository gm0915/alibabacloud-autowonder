import { forwardRef, useState, type ReactElement, type RefAttributes } from 'react';
import { Select as AntSelect, type SelectProps } from 'antd';
import type { RefSelectProps, BaseOptionType, DefaultOptionType } from 'antd/es/select';
import { useTranslation } from 'react-i18next';
import { useDisplayMode } from '@/shared/layout/DisplayModeProvider';
import { AwStrokeIcon } from './AwStrokeIcon';
import './adaptiveSelect.css';

// Keep rc-select as the owner of search, virtualisation, form events and keyboard navigation.
const AdaptiveSelect = forwardRef<RefSelectProps, SelectProps>(function AdaptiveSelect(props, ref) {
  const { isMobile } = useDisplayMode();
  const { t } = useTranslation('common');
  const [opened, setOpened] = useState(props.defaultOpen ?? false);
  if (!isMobile) return <AntSelect {...props} ref={ref} />;
  const { onDropdownVisibleChange, dropdownRender, ...rest } = props;
  const popup = props.popupRender ?? dropdownRender;
  const changeOpen = (value: boolean) => {
    setOpened(value);
    (props.onOpenChange ?? onDropdownVisibleChange)?.(value);
  };
  const label =
    props['aria-label'] || (typeof props.placeholder === 'string' && props.placeholder) || t('mention.select');
  const close = () => changeOpen(false);
  return (
    <AntSelect
      {...rest}
      ref={ref}
      open={props.open ?? opened}
      onOpenChange={changeOpen}
      classNames={{
        ...props.classNames,
        popup: { root: ['aw-choice-sheet', props.classNames?.popup?.root].filter(Boolean).join(' ') },
      }}
      suffixIcon={
        props.suffixIcon === undefined && !props.loading ? (
          <AwStrokeIcon name="chev-d" size={17} />
        ) : (
          props.suffixIcon
        )
      }
      listHeight={Math.min(props.listHeight ?? 320, Math.round(window.innerHeight * 0.43))}
      listItemHeight={props.listItemHeight ?? 48}
      popupRender={(menu) => (
        <>
          <div className="aw-choice-mask" aria-hidden="true" onClick={close} />
          <div className="aw-choice-heading" onMouseDown={(event) => event.preventDefault()}>
            <strong>{label}</strong>
            <button type="button" onClick={close} aria-label={t('overlay.close')}>
              <AwStrokeIcon name="x" size={19} />
            </button>
          </div>
          {popup ? popup(menu) : menu}
        </>
      )}
    />
  );
});

// Preserve the generic option/value overload and Option/OptGroup JSX syntax.
type SelectComponent = <Value = unknown, Option extends BaseOptionType = DefaultOptionType>(
  props: SelectProps<Value, Option> & RefAttributes<RefSelectProps>,
) => ReactElement;
export const Select = Object.assign(AdaptiveSelect as SelectComponent, {
  Option: AntSelect.Option,
  OptGroup: AntSelect.OptGroup,
});
