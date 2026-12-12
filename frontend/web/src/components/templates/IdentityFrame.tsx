import type { ReactNode } from 'react';
import { Link } from 'react-router-dom';

export function IdentityFrame({ children }: { children: ReactNode }) {
  return <main className="identity-frame">
    <aside className="identity-frame-side">
      <Link to="/" className="identity-frame-brand">REBOOT</Link>
      <p>Give your devices a <em>second life.</em></p>
      <div className="identity-frame-ring" aria-hidden="true">↻</div>
    </aside>
    <div className="identity-frame-content">
      <Link to="/" className="identity-home-link"><span aria-hidden="true">← </span>Back to home</Link>
      {children}
    </div>
  </main>;
}

export function IdentityProgress({ message }: { message: string }) {
  return <IdentityFrame>
    <section className="card auth-card identity-progress" aria-busy="true">
      <p className="spinner" role="status">{message}</p>
    </section>
  </IdentityFrame>;
}
