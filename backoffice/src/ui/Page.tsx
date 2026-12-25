import { type ReactNode, useEffect, useRef } from "react";

type PageProps = { title: string; actions?: ReactNode; children: ReactNode };

/** The heading takes the focus when a page opens, so that a screen reader says where one has arrived. */
export function Page({ title, actions, children }: PageProps) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => heading.current?.focus(), []);
  return (
    <>
      <title>{`${title} - Back office`}</title>
      <header className="page-header">
        <h1 ref={heading} tabIndex={-1}>
          {title}
        </h1>
        {actions && <div className="actions">{actions}</div>}
      </header>
      {children}
    </>
  );
}
