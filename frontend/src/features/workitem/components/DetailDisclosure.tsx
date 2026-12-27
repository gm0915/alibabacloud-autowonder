import { forwardRef, useImperativeHandle, useLayoutEffect, useRef, useState, type ComponentPropsWithoutRef, type ReactNode } from 'react';

type DetailDisclosureProps = Omit<ComponentPropsWithoutRef<'details'>, 'title'> & {
  mobile: boolean;
  title: ReactNode;
  revealRequest?: number;
};

export const DetailDisclosure = forwardRef<HTMLDetailsElement, DetailDisclosureProps>(
  function DetailDisclosure({ mobile, title, revealRequest = 0, children, ...props }, ref) {
    const [expanded, setExpanded] = useState(true);
    const element = useRef<HTMLDetailsElement>(null);
    const handledRequest = useRef(0);
    useImperativeHandle(ref, () => element.current!);
    useLayoutEffect(() => {
      if (revealRequest === handledRequest.current) return;
      handledRequest.current = revealRequest;
      if (!mobile || revealRequest === 0) return;
      setExpanded(true);
      const frame = requestAnimationFrame(() => element.current?.scrollIntoView?.({ block: 'start', behavior: 'smooth' }));
      return () => cancelAnimationFrame(frame);
    }, [mobile, revealRequest]);
    return <details {...props} ref={element} open={!mobile || expanded}>
      <summary hidden={!mobile} className="workitem-auxiliary-summary" onClick={event => {
        event.preventDefault();
        setExpanded(value => !value);
      }}>{title}</summary>
      {children}
    </details>;
  },
);
